// SPDX-License-Identifier: Apache-2.0
package jakarta.enterprise.context;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A stand-in for the CDI annotation of the same name. The REST client module must not depend on the CDI API, which its
 * build enforces, yet it recognises a CDI normal scope by the name of this meta-annotation, so the tests need a type
 * with that name.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.ANNOTATION_TYPE)
public @interface NormalScope {
}
