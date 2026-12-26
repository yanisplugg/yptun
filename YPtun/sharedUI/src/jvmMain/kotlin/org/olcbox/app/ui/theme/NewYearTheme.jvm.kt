package org.olcbox.app.ui.theme

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale

actual object NewYearTheme {
    actual fun shouldAutoEnable(): Boolean {
        val cal = Calendar.getInstance()
        if (cal !is GregorianCalendar) return false
        val ymd = cal.get(Calendar.YEAR) * 10000 + (cal.get(Calendar.MONTH) + 1) * 100 + cal.get(Calendar.DAY_OF_MONTH)
        if (ymd !in 20261226..20270114) return false

        val locale = Locale.getDefault()
        val fmt = DateFormat.getDateInstance(DateFormat.SHORT, locale) as? SimpleDateFormat ?: return false
        val pattern = fmt.toPattern().replace(Regex("'[^']*'"), "")
        val idxD = pattern.indexOf('d')
        val idxM = pattern.indexOf('M')
        val idxY = pattern.indexOf('y')
        if (idxD < 0 || idxM < 0 || idxY < 0) return false
        // American (M/d/y) or European (d/M/y, d.M.y) — year strictly last.
        val isAmerican = idxM < idxD && idxD < idxY
        val isEuropean = idxD < idxM && idxM < idxY
        return isAmerican || isEuropean
    }
}
