// Copyright (c) Cratis. All rights reserved.
// Licensed under the MIT license. See LICENSE file in the project root for full license information.

package io.cratis.arc.authorization

/**
 * Marks a [Role] as a system owner role: a role for the organization that owns the solution, such as the staff of the
 * company that runs a service for its customers.
 *
 * It is surfaced, and can be assigned, only in the system owner tenant. Whatever manages role assignments for the product,
 * such as Cratis Identity, refuses to assign it to anyone in another tenant, and a person who holds it in the system owner
 * tenant holds it in every tenant they enter. The marker grants the role to nobody. It is not the same as
 * [Role.operatorOnly], which says who may assign a role rather than where.
 */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
public annotation class SystemOwnerRole
