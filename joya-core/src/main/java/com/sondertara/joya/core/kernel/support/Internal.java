package com.sondertara.joya.core.kernel.support;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记框架跨包/跨模块内部协作入口（非稳定对外契约）。
 *
 * <p>被标记的类型、构造器或方法仅因 Java 包级可见性限制而声明为 {@code public}，
 * 外部业务代码不应直接依赖，框架有权在次版本中调整其签名或移除。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.CONSTRUCTOR, ElementType.METHOD})
public @interface Internal {
}
