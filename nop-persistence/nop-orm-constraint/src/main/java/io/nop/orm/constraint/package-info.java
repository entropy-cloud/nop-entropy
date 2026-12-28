/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 */
/**
 * ORM adapters for the constraint SPI (roadmap WI5): read-only facades from ORM entity models to
 * {@code IConstraintSchema}/{@code IPropertyResolver}. ORM stays the owner of the storage mapping;
 * the adapters only answer queries and depend on nop-orm + nop-constraint only.
 */
package io.nop.orm.constraint;
