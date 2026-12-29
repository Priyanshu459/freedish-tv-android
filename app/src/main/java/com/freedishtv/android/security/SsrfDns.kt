package com.freedishtv.android.security

import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy
import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

class SsrfDns(
    private val policy: SsrfPolicy = SsrfPolicy.Strict,
    private val resolver: (String) -> List<InetAddress> = { host ->
        InetAddress.getAllByName(host).toList()
    },
) : Dns {

    override fun lookup(hostname: String): List<InetAddress> {
        val cleanHost = SsrfValidator.normalizeHostname(hostname)
        if (cleanHost.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "Hostname is empty.",
            )
        }

        val allowLoopback = policy is SsrfPolicy.Test &&
            policy.allowTestLoopbackPorts.isNotEmpty() &&
            SsrfValidator.isLoopbackHostname(cleanHost)

        if (!allowLoopback && SsrfValidator.isBlockedHostname(cleanHost)) {
            throw SsrfException(
                code = SsrfErrorCode.SSRF_BLOCKED,
                httpStatusCode = 403,
                message = "Blocked local or internal hostname \"$cleanHost\".",
            )
        }

        val addresses = try {
            resolver(cleanHost)
        } catch (e: UnknownHostException) {
            throw e
        } catch (e: SsrfException) {
            throw e
        } catch (e: Exception) {
            throw UnknownHostException("DNS lookup failed for $cleanHost: ${e.message}").apply {
                initCause(e)
            }
        }

        if (addresses.isEmpty()) {
            throw UnknownHostException("No DNS records found for $cleanHost")
        }

        for (address in addresses) {
            if (allowLoopback && SsrfValidator.isLoopbackIp(address)) {
                continue
            }
            if (SsrfValidator.isBlockedIp(address)) {
                throw SsrfException(
                    code = SsrfErrorCode.SSRF_BLOCKED,
                    httpStatusCode = 403,
                    message = "Hostname \"$cleanHost\" resolved to a blocked private or reserved IP address.",
                )
            }
        }

        return addresses
    }
}
