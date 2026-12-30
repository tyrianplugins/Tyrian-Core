package com.tyrianplugins.tyrian.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a method in {@link Hooks} that takes the place of a call in plugin code. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface Hook {

    /** Internal names of the classes whose method is replaced. */
    String[] owner();

    String name();

    /** True if the original is static. Otherwise the hook's first parameter is the object it was called on. */
    boolean isStatic() default false;
}
