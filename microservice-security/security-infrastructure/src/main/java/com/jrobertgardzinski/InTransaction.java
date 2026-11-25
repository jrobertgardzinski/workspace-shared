package com.jrobertgardzinski;

import io.micronaut.aop.Around;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The request this method answers is one unit of work: whatever the use case behind it writes is
 * committed together when the method returns and rolled back together when it throws.
 *
 * <p>It stands on the entry point (a controller method) because that is the first place a
 * framework annotation can stand. The use cases are plain classes built with {@code new} in
 * {@link BeanFactory}; putting the advice on their factory methods was tried on 2026-11-25 and
 * does not hold: Micronaut proxies such a bean only in a mode it documents as undefined
 * behaviour, and the proxy then asks the context for the use case's constructor arguments on its
 * own, which fails for every use case that takes one of several beans of a type.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Around
@interface InTransaction {
}
