package com.kkabi.statuswidget

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.2.7 HTTP 허용 범위 회귀 방지 — 평문 HTTP 는 `swopenapi.seoul.go.kr` 도메인 하나에만 허용하고,
 * 나머지 도메인(Worker `/metrics` 등)은 HTTPS 전용이어야 한다.
 */
class NetworkSecurityConfigTest {

    private fun projectFile(relative: String): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("테스트 대상 파일을 찾지 못했습니다: $relative")
    }

    @Test
    fun onlySeoulSubwayDomainAllowsCleartextHttp() {
        val xml = projectFile("app/src/main/res/xml/network_security_config.xml").readText()
        assertTrue(xml.contains("<base-config cleartextTrafficPermitted=\"false\" />"))
        assertTrue(xml.contains("<domain-config cleartextTrafficPermitted=\"true\">"))
        assertTrue(xml.contains("<domain includeSubdomains=\"false\">swopenapi.seoul.go.kr</domain>"))
        // domain-config 는 도메인 하나만 — 다른 도메인이 섞이면 실패한다.
        assertEquals(1, Regex("<domain\\s").findAll(xml).count())
        assertEquals(1, Regex("<domain-config\\s").findAll(xml).count())
    }

    @Test
    fun manifestWiresNetworkSecurityConfigAndKeepsInternetOnlyPermission() {
        val manifest = projectFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:networkSecurityConfig=\"@xml/network_security_config\""))
        assertTrue(manifest.contains("android:usesCleartextTraffic=\"false\""))
        assertTrue(manifest.contains("<uses-permission android:name=\"android.permission.INTERNET\" />"))
        assertEquals(1, Regex("<uses-permission\\b").findAll(manifest).count())
    }

    @Test
    fun subwayUrlUsesHttpForTheAllowedDomainOnly() {
        assertEquals("http://swopenapi.seoul.go.kr", SUBWAY_API_HOST)
        assertTrue(buildSubwayUrl("KEY123", "4호선")!!.startsWith("http://swopenapi.seoul.go.kr/"))
    }
}
