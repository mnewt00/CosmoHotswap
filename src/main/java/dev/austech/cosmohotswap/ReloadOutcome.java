/*
 * Copyright (C) 2026 AusTech Development
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 */

package dev.austech.cosmohotswap;

/**
 * Outcome recorded for a single hot-reloaded class during a batch run.
 */
public final class ReloadOutcome {

    public enum Category {
        MODULE,
        LISTENER,
        COSMO_COMMAND,
        BUKKIT_COMMAND,
        COSMO_MENU,
        HOTSWAP,
        ERROR
    }

    private final Class<?> targetClass;
    private final ReloadKind kind;
    private final Category category;
    private final String detail;
    private final Throwable error;

    public ReloadOutcome(Class<?> targetClass, ReloadKind kind, Category category, String detail) {
        this(targetClass, kind, category, detail, null);
    }

    public ReloadOutcome(Class<?> targetClass, ReloadKind kind, Category category, String detail, Throwable error) {
        this.targetClass = targetClass;
        this.kind = kind;
        this.category = category;
        this.detail = detail;
        this.error = error;
    }

    public Class<?> getTargetClass() {
        return targetClass;
    }

    public ReloadKind getKind() {
        return kind;
    }

    public Category getCategory() {
        return category;
    }

    public String getDetail() {
        return detail;
    }

    public Throwable getError() {
        return error;
    }
}
