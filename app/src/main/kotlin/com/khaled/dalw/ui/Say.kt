package com.khaled.dalw.ui

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast

/** رسالة سريعة. على أندرويد 7.1 يتوقف التطبيق كله إن تأخر عرضها، فنتجاهلها هناك بدل ذلك. */
fun Context.say(text: CharSequence, long: Boolean = false) {
    val context = if (Build.VERSION.SDK_INT == 25) Patient(this) else this
    Toast.makeText(context, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
}

fun Context.say(id: Int, long: Boolean = false) = say(getText(id), long)

private class Patient(base: Context) : ContextWrapper(base) {
    override fun getApplicationContext(): Context = this

    // الرسالة تأخذ سياقها من منشئ الواجهات، فلا بد أن يعود إلينا هو أيضًا.
    override fun getSystemService(name: String): Any? = when (val service = super.getSystemService(name)) {
        is WindowManager -> Quiet(service)
        is LayoutInflater -> service.cloneInContext(this)
        else -> service
    }
}

private class Quiet(private val real: WindowManager) : WindowManager by real {
    override fun addView(view: View, params: ViewGroup.LayoutParams) {
        try {
            real.addView(view, params)
        } catch (_: WindowManager.BadTokenException) {
        }
    }
}
