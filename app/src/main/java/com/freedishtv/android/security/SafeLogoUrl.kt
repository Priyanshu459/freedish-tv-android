package com.freedishtv.android.security

import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy

object SafeLogoUrl {
    const val MIN_LOGO_DIMENSION_PX = 16

    fun isSafePublicLogoUrl(raw: String?): Boolean {
        val trimmed = raw?.trim() ?: return false
        if (trimmed.isEmpty()) return false
        return try {
            SsrfValidator.validateUrl(trimmed, SsrfPolicy.Strict)
            true
        } catch (_: SsrfException) {
            false
        }
    }

    fun isValidLogoDimensions(width: Int, height: Int): Boolean {
        return width >= MIN_LOGO_DIMENSION_PX && height >= MIN_LOGO_DIMENSION_PX
    }
}
