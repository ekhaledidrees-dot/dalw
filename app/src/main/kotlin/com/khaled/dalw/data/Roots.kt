// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.data

import android.content.Context
import android.os.Build
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/**
 * الهواتف القديمة لا تعرف جهات التوثيق الحديثة، فترفض مواقع سليمة. نضيف قائمة موزيلا المرفقة في نسختها.
 * التحقق من الشهادات واسم الموقع كامل كما هو.
 */
fun OkHttpClient.Builder.modernRoots(context: Context): OkHttpClient.Builder {
    if (Build.VERSION.SDK_INT >= 26) return this
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
    val roots = runCatching { context.assets.open("roots.pem").use { it.readBytes() } }.getOrNull() ?: return this
    val factory = CertificateFactory.getInstance("X.509")
    Regex("-----BEGIN CERTIFICATE-----[^-]+-----END CERTIFICATE-----").findAll(String(roots)).forEachIndexed { i, pem ->
        runCatching { store.setCertificateEntry("root$i", factory.generateCertificate(pem.value.byteInputStream())) }
    }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }.trustManagers.filterIsInstance<X509TrustManager>().first()
    return sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory, trust)
}
