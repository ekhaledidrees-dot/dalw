// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.khaled.dalw.BuildConfig
import java.security.MessageDigest

/** صفحة فحص الملف. البصمة نفسها منشورة في khaledidrees.com/.well-known/assetlinks.json. */
const val VERIFY = "https://dalw.khaledidrees.com/verify/"

/** بصمة شهادة خالد ادريس. لا يوقّع بها غيره، فكل نسخة عُدّلت تحمل بصمة أخرى. متجر يعيد التوقيع بمفتاحه يحتاج إضافة بصمته هنا. */
const val OWNER_CERT = "65d938d61c44ead78ef2526cc58d67570d88656b1723b47fc152971dbbac03f7"

fun certOf(signature: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(signature).joinToString("") { "%02x".format(it) }

/** هل وقّع خالد ادريس هذه النسخة؟ نسخة التجربة موقّعة بمفتاح المطوّر، فلا تُفحص. */
fun isOfficial(context: Context): Boolean {
    if (BuildConfig.DEBUG) return true
    val packages = context.packageManager
    val signers = if (Build.VERSION.SDK_INT >= 28) {
        packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
    } else {
        @Suppress("DEPRECATION", "PackageManagerGetSignatures")
        packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
    }
    return signers?.singleOrNull()?.let { certOf(it.toByteArray()) } == OWNER_CERT
}
