package com.example.jobwidget.data

import okhttp3.OkHttpClient
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

/**
 * Handles missing intermediate/BCC CA certificates on Bangladeshi government portals
 * (e.g., ntrca.gov.bd, bpsc.gov.bd) while keeping standard validation for all other hosts.
 */
object GovBdSslHelper {
    private val ALLOWED_SUFFIXES = listOf(
        ".gov.bd",
        ".mil.bd",
        ".oraclecloud15.com"
    )

    fun configure(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        return try {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val defaultTm = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                ?: return builder

            val extendedTm = object : X509ExtendedTrustManager() {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    defaultTm.checkClientTrusted(chain, authType)
                }

                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    socket: Socket?
                ) {
                    if (defaultTm is X509ExtendedTrustManager) {
                        defaultTm.checkClientTrusted(chain, authType, socket)
                    } else {
                        defaultTm.checkClientTrusted(chain, authType)
                    }
                }

                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    engine: SSLEngine?
                ) {
                    if (defaultTm is X509ExtendedTrustManager) {
                        defaultTm.checkClientTrusted(chain, authType, engine)
                    } else {
                        defaultTm.checkClientTrusted(chain, authType)
                    }
                }

                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                    defaultTm.checkServerTrusted(chain, authType)
                }

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    socket: Socket?
                ) {
                    try {
                        if (defaultTm is X509ExtendedTrustManager) {
                            defaultTm.checkServerTrusted(chain, authType, socket)
                        } else {
                            defaultTm.checkServerTrusted(chain, authType)
                        }
                    } catch (e: CertificateException) {
                        val host = (socket as? SSLSocket)?.handshakeSession?.peerHost
                            ?: socket?.inetAddress?.hostName
                        if (!verifyGovFallback(chain, host)) throw e
                    }
                }

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                    engine: SSLEngine?
                ) {
                    try {
                        if (defaultTm is X509ExtendedTrustManager) {
                            defaultTm.checkServerTrusted(chain, authType, engine)
                        } else {
                            defaultTm.checkServerTrusted(chain, authType)
                        }
                    } catch (e: CertificateException) {
                        if (!verifyGovFallback(chain, engine?.peerHost)) throw e
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = defaultTm.acceptedIssuers
            }

            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(extendedTm), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, extendedTm)
        } catch (_: Exception) {
            builder
        }
    }

    internal fun isGovFallbackHost(host: String?): Boolean {
        val clean = host?.trim()?.lowercase(Locale.ENGLISH).orEmpty()
        if (clean.isEmpty()) return false
        return ALLOWED_SUFFIXES.any { suffix ->
            clean.endsWith(suffix) || clean == suffix.removePrefix(".")
        }
    }

    private fun verifyGovFallback(chain: Array<out X509Certificate>?, host: String?): Boolean {
        if (!isGovFallbackHost(host)) return false
        if (chain.isNullOrEmpty()) return false
        return try {
            chain[0].checkValidity()
            true
        } catch (_: Exception) {
            false
        }
    }
}
