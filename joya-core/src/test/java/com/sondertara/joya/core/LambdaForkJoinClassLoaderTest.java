package com.sondertara.joya.core;

import com.sondertara.joya.utils.LambdaUtils;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 隔离 ClassLoader + ForkJoinPool 丢失 TCCL 场景下的 Lambda 列名与 Record 构造器解析回归测试。
 *
 * <p>复现 Spring Boot Fat JAR（{@code LaunchedClassLoader}）、DevTools（{@code RestartClassLoader}）
 * 或 Tomcat（{@code WebappClassLoader}）环境下 {@code ForkJoinPool} 工作线程 TCCL 退化为 {@code null}
 * 或系统类加载器时，ORM 框架解析 {@code Entity::getXxx} / {@code View::new} 易报 {@link ClassNotFoundException}
 * 的经典故障，确保 Joya 始终优先通过 Lambda 合成类自身的 {@link ClassLoader} 完成解析。
 */
class LambdaForkJoinClassLoaderTest {

    private static final String ISOLATED_PKG = "com.sondertara.joya.isolated";
    private static final String ENTITY_FQCN = ISOLATED_PKG + ".IsolatedUser";
    private static final String STATUS_FQCN = ISOLATED_PKG + ".IsolatedStatus";
    private static final String VIEW_FQCN = ISOLATED_PKG + ".IsolatedUserView";
    private static final String WORKLOAD_FQCN = ISOLATED_PKG + ".IsolatedWorkload";

    private JoyaClient client;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:joya_fjp_" + UUID.randomUUID().toString().replace("-", "") + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.client = JoyaClient.create(ds);

        client.sql("""
                CREATE TABLE t_fjp_isolated_user (
                    id BIGINT PRIMARY KEY,
                    code VARCHAR(32) NOT NULL,
                    display_name VARCHAR(64) NOT NULL,
                    status VARCHAR(16) NOT NULL
                )
                """).update();
        client.sql("""
                INSERT INTO t_fjp_isolated_user (id, code, display_name, status) VALUES
                (1, 'U-01', 'alice', 'ACTIVE'),
                (2, 'U-02', 'bob', 'DISABLED')
                """).update();
    }

    @Test
    void isolatedEntityLambdas_workInForkJoinPoolWhenTcclIsNull(@TempDir Path tempDir) throws Exception {
        Path classesDir = compileIsolatedSources(tempDir);
        assertIsolatedTypesHiddenFromCoreClassLoader();

        // 模拟 JDK 9+ InnocuousForkJoinWorkerThread：工作线程 TCCL 为 null
        runInForkJoinPoolWithTccl(null, () -> {
            try (URLClassLoader isolatedLoader = newIsolatedLoader(classesDir)) {
                Class<?> workload = loadIsolatedWorkload(isolatedLoader);
                Method queryMethod = workload.getMethod("executeEndToEnd", JoyaClient.class);

                @SuppressWarnings("unchecked")
                List<String> summary = (List<String>) queryMethod.invoke(null, client);
                assertEquals(List.of("entity:alice:ACTIVE", "col:alice", "view:1:alice:ACTIVE", "updated:1"), summary);
                assertEquals("U-01-FJP", client.sql("SELECT code FROM t_fjp_isolated_user WHERE id = 1").value(String.class).orElseThrow());
            }
        });
    }

    @Test
    void isolatedEntityLambdas_workConcurrentlyInForkJoinPoolWhenTcclIsSystemLoader(@TempDir Path tempDir) throws Exception {
        Path classesDir = compileIsolatedSources(tempDir);
        assertIsolatedTypesHiddenFromCoreClassLoader();

        // 模拟 Spring Boot Fat JAR：ForkJoinPool.commonPool() 线程 TCCL 为 AppClassLoader，看不到 LaunchedClassLoader 中的实体类
        ClassLoader parentLoader = ClassLoader.getSystemClassLoader();
        runInForkJoinPoolWithTccl(parentLoader, () -> {
            try (URLClassLoader isolatedLoader = newIsolatedLoader(classesDir)) {
                Class<?> workload = loadIsolatedWorkload(isolatedLoader);
                Method parallelMethod = workload.getMethod("executeParallelQueries", JoyaClient.class, int.class);

                @SuppressWarnings("unchecked")
                List<String> results = (List<String>) parallelMethod.invoke(null, client, 8);
                assertEquals(8, results.size());
                for (String item : results) {
                    assertEquals("1:alice:ACTIVE", item);
                }
            }
        });
    }

    @Test
    void isolatedRecordOrderVerifier_detectsSwappedColumnsInForkJoinPoolWithoutTccl(@TempDir Path tempDir) throws Exception {
        Path classesDir = compileIsolatedSources(tempDir);
        assertIsolatedTypesHiddenFromCoreClassLoader();

        // RecordOrderVerifier 也通过 mapper.getClass().getClassLoader() 加载 record 类，在 TCCL 丢失时不得退化跳过校验
        runInForkJoinPoolWithTccl(null, () -> {
            try (URLClassLoader isolatedLoader = newIsolatedLoader(classesDir)) {
                Class<?> workload = loadIsolatedWorkload(isolatedLoader);
                Method swappedMethod = workload.getMethod("executeSwappedRecordProjection", JoyaClient.class);

                InvocationTargetException ex = assertThrows(
                        InvocationTargetException.class,
                        () -> swappedMethod.invoke(null, client));
                assertTrue(ex.getCause() instanceof IllegalStateException,
                        "Expected IllegalStateException for swapped record order, got: " + ex.getCause());
                assertTrue(ex.getCause().getMessage().contains("IsolatedSwappedPair"),
                        "Unexpected message: " + ex.getCause().getMessage());
            }
        });
    }

    private static void assertIsolatedTypesHiddenFromCoreClassLoader() {
        ClassLoader coreLoader = LambdaUtils.class.getClassLoader();
        assertThrows(ClassNotFoundException.class, () -> Class.forName(ENTITY_FQCN, false, coreLoader));
        assertThrows(ClassNotFoundException.class, () -> Class.forName(STATUS_FQCN, false, coreLoader));
        assertThrows(ClassNotFoundException.class, () -> Class.forName(VIEW_FQCN, false, coreLoader));
    }

    private static URLClassLoader newIsolatedLoader(Path classesDir) throws IOException {
        return new URLClassLoader(
                new URL[]{classesDir.toUri().toURL()},
                LambdaForkJoinClassLoaderTest.class.getClassLoader());
    }

    private static Class<?> loadIsolatedWorkload(URLClassLoader isolatedLoader) throws ClassNotFoundException {
        Class<?> workload = Class.forName(WORKLOAD_FQCN, true, isolatedLoader);
        assertNotSame(LambdaUtils.class.getClassLoader(), workload.getClassLoader(),
                "Isolated workload must be loaded by child URLClassLoader");
        return workload;
    }

    private static void runInForkJoinPoolWithTccl(ClassLoader workerTccl, ThrowingRunnable task) throws Exception {
        ForkJoinPool.ForkJoinWorkerThreadFactory factory = pool -> {
            ForkJoinWorkerThread thread = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
            thread.setContextClassLoader(workerTccl);
            return thread;
        };
        ForkJoinPool pool = new ForkJoinPool(4, factory, null, false);
        try {
            pool.submit(() -> {
                assertTrue(Thread.currentThread() instanceof ForkJoinWorkerThread);
                assertEquals(workerTccl, Thread.currentThread().getContextClassLoader());
                try {
                    task.run();
                } catch (Exception e) {
                    sneakyThrow(e);
                }
            }).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static Path compileIsolatedSources(Path tempDir) throws IOException {
        Path srcDir = tempDir.resolve("src");
        Path classesDir = tempDir.resolve("classes");
        Path pkgDir = srcDir.resolve(ISOLATED_PKG.replace('.', '/'));
        Files.createDirectories(pkgDir);
        Files.createDirectories(classesDir);

        Path statusFile = pkgDir.resolve("IsolatedStatus.java");
        Path entityFile = pkgDir.resolve("IsolatedUser.java");
        Path viewFile = pkgDir.resolve("IsolatedUserView.java");
        Path swappedPairFile = pkgDir.resolve("IsolatedSwappedPair.java");
        Path workloadFile = pkgDir.resolve("IsolatedWorkload.java");

        Files.writeString(statusFile, """
                package com.sondertara.joya.isolated;

                public enum IsolatedStatus {
                    ACTIVE, DISABLED
                }
                """, StandardCharsets.UTF_8);

        Files.writeString(entityFile, """
                package com.sondertara.joya.isolated;

                import javax.persistence.Column;
                import javax.persistence.Entity;
                import javax.persistence.Id;
                import javax.persistence.Table;

                @Entity
                @Table(name = "t_fjp_isolated_user")
                public class IsolatedUser {
                    @Id
                    private Long id;
                    @Column(name = "code")
                    private String code;
                    @Column(name = "display_name")
                    private String displayName;
                    @Column(name = "status")
                    private IsolatedStatus status;

                    public Long getId() {
                        return id;
                    }

                    public void setId(Long id) {
                        this.id = id;
                    }

                    public String getCode() {
                        return code;
                    }

                    public void setCode(String code) {
                        this.code = code;
                    }

                    public String getDisplayName() {
                        return displayName;
                    }

                    public void setDisplayName(String displayName) {
                        this.displayName = displayName;
                    }

                    public IsolatedStatus getStatus() {
                        return status;
                    }

                    public void setStatus(IsolatedStatus status) {
                        this.status = status;
                    }
                }
                """, StandardCharsets.UTF_8);

        Files.writeString(viewFile, """
                package com.sondertara.joya.isolated;

                public record IsolatedUserView(Long id, String displayName, IsolatedStatus status) {
                }
                """, StandardCharsets.UTF_8);

        Files.writeString(swappedPairFile, """
                package com.sondertara.joya.isolated;

                public record IsolatedSwappedPair(String code, String displayName) {
                }
                """, StandardCharsets.UTF_8);

        Files.writeString(workloadFile, """
                package com.sondertara.joya.isolated;

                import com.sondertara.joya.core.JoyaClient;

                import java.util.ArrayList;
                import java.util.List;
                import java.util.stream.IntStream;

                public final class IsolatedWorkload {

                    private IsolatedWorkload() {
                    }

                    public static List<String> executeEndToEnd(JoyaClient client) {
                        List<String> summary = new ArrayList<>();

                        List<IsolatedUser> entities = client.from(IsolatedUser.class)
                                .where(w -> w.eq(IsolatedUser::getDisplayName, "alice")
                                        .eq(IsolatedUser::getStatus, IsolatedStatus.ACTIVE))
                                .orderByAsc(IsolatedUser::getId)
                                .list();
                        IsolatedUser first = entities.get(0);
                        summary.add("entity:" + first.getDisplayName() + ":" + first.getStatus());

                        List<String> names = client.from(IsolatedUser.class)
                                .where(w -> w.eq(IsolatedUser::getStatus, IsolatedStatus.ACTIVE))
                                .select(IsolatedUser::getDisplayName)
                                .list();
                        summary.add("col:" + names.get(0));

                        List<IsolatedUserView> views = client.from(IsolatedUser.class)
                                .where(w -> w.eq(IsolatedUser::getId, 1L))
                                .select(IsolatedUser::getId, IsolatedUser::getDisplayName, IsolatedUser::getStatus)
                                .list(IsolatedUserView::new);
                        IsolatedUserView view = views.get(0);
                        summary.add("view:" + view.id() + ":" + view.displayName() + ":" + view.status());

                        long updated = client.of(IsolatedUser.class)
                                .update()
                                .set(IsolatedUser::getCode, "U-01-FJP")
                                .where(w -> w.eq(IsolatedUser::getId, 1L))
                                .execute()
                                .affectedRows();
                        summary.add("updated:" + updated);

                        return summary;
                    }

                    public static List<String> executeParallelQueries(JoyaClient client, int tasks) {
                        ClassLoader expectedTccl = ClassLoader.getSystemClassLoader();
                        return IntStream.range(0, tasks)
                                .parallel()
                                .mapToObj(i -> {
                                    if (!(Thread.currentThread() instanceof java.util.concurrent.ForkJoinWorkerThread)) {
                                        throw new IllegalStateException("Expected ForkJoinWorkerThread, got " + Thread.currentThread());
                                    }
                                    if (Thread.currentThread().getContextClassLoader() != expectedTccl) {
                                        throw new IllegalStateException("Unexpected TCCL: " + Thread.currentThread().getContextClassLoader());
                                    }
                                    return client.from(IsolatedUser.class)
                                            .where(w -> w.eq(IsolatedUser::getDisplayName, "alice")
                                                    .eq(IsolatedUser::getStatus, IsolatedStatus.ACTIVE))
                                            .select(IsolatedUser::getId, IsolatedUser::getDisplayName, IsolatedUser::getStatus)
                                            .list(IsolatedUserView::new)
                                            .get(0);
                                })
                                .map(v -> v.id() + ":" + v.displayName() + ":" + v.status())
                                .toList();
                    }

                    public static List<IsolatedSwappedPair> executeSwappedRecordProjection(JoyaClient client) {
                        return client.from(IsolatedUser.class)
                                .select(IsolatedUser::getDisplayName, IsolatedUser::getCode)
                                .list(IsolatedSwappedPair::new);
                    }
                }
                """, StandardCharsets.UTF_8);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK JavaCompiler is required to run isolated ClassLoader test");

        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromPaths(
                    List.of(statusFile, entityFile, viewFile, swappedPairFile, workloadFile));
            List<String> options = List.of(
                    "--release", "17",
                    "-classpath", buildCompilerClasspath(),
                    "-d", classesDir.toString());
            Boolean ok = compiler.getTask(null, fileManager, diagnostics, options, null, units).call();
            if (!Boolean.TRUE.equals(ok)) {
                StringBuilder errors = new StringBuilder("Failed to compile isolated test sources:\n");
                for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                    errors.append(d).append('\n');
                }
                throw new IllegalStateException(errors.toString());
            }
        }
        return classesDir;
    }

    private static String buildCompilerClasspath() {
        Set<String> entries = new LinkedHashSet<>();
        String jvmClasspath = System.getProperty("java.class.path");
        if (jvmClasspath != null && !jvmClasspath.isBlank()) {
            for (String entry : jvmClasspath.split(File.pathSeparator)) {
                if (!entry.isBlank()) {
                    entries.add(entry);
                }
            }
        }
        addCodeSourceLocation(entries, JoyaClient.class);
        addCodeSourceLocation(entries, javax.persistence.Entity.class);
        return String.join(File.pathSeparator, new ArrayList<>(entries));
    }

    private static void addCodeSourceLocation(Set<String> entries, Class<?> anchor) {
        if (anchor.getProtectionDomain() != null && anchor.getProtectionDomain().getCodeSource() != null) {
            URL location = anchor.getProtectionDomain().getCodeSource().getLocation();
            if (location != null) {
                try {
                    entries.add(Path.of(location.toURI()).toString());
                } catch (Exception ignored) {
                }
            }
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable t) throws E {
        throw (E) t;
    }
}
