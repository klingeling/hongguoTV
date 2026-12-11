// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 覆盖官网 403/444 被拦截后切到匿名 App 搜索的恢复路径。 */
class SearchRecoveryTest {
    private class Fixture {
        var now = 1_800_500_000_000L
        var registrations = 0
        val requests = mutableListOf<Request>()
        val session =
            PlaybackDeviceSession {
                registrations++
                DeviceRegister.Registered("${333 + registrations}", "444", cookies = mapOf("ttreq" to "anonymous"))
            }
        var respond: (Request) -> Pair<Int, String> = { 444 to "Access Denied" }
        val http =
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    requests += request
                    val (code, body) = respond(request)
                    Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("test")
                        .body(body.toResponseBody())
                        .build()
                }
                .build()
        val repo = ContentRepository(http, { now }, session, sleep = {})
        val appRequests get() = requests.filter { it.url.encodedPath == "/reading/bookapi/search/tab/v" }
        val webRequests get() = requests.filter { it.url.encodedPath == "/api/search/result" }
    }

    private fun tab(request: Request, more: Boolean = false, empty: Boolean = false): String {
        val type = request.url.queryParameter("tab_type")!!.toInt()
        val offset = request.url.queryParameter("offset")!!.toInt()
        val row =
            JSONObject().put(
                "video_data",
                JSONArray().put(
                    JSONObject()
                        .put("series_id", "${type * 100 + offset}")
                        .put("title", "测试${if (type == 19) "漫剧" else "短剧"}$offset"),
                ),
            )
        return JSONObject()
            .put("code", 0)
            .put(
                "search_tabs",
                JSONArray().put(
                    JSONObject()
                        .put("tab_type", type)
                        .put("has_more", more)
                        .put("search_id", "session-$type")
                        .put("passback", "cursor-$type-$offset")
                        .put("next_offset", offset + type)
                        .put("data", if (empty) JSONArray() else JSONArray().put(row)),
                ),
            )
            .toString()
    }

    private fun Fixture.recover(blocked: Int = 444, more: Boolean = false) {
        respond = { request ->
            if (request.url.host == "hongguoduanju.com") blocked to "Access Denied"
            else 200 to tab(request, more)
        }
    }

    @Test
    fun `官网 403 与 444 都切换到两个已注册 App 内容类型`() {
        for (blocked in listOf(403, 444)) {
            val f = Fixture().apply { recover(blocked, more = true) }
            val first = f.repo.searchAll("测试")
            val second = f.repo.searchAll("测试", 2)
            assertEquals(setOf("1900", "1100"), first.items.map { it.id }.toSet())
            assertEquals(setOf("1919", "1111"), second.items.map { it.id }.toSet())
            assertTrue(first.hasMore)
            // 同一关键词只撞一次被拒绝的官网入口。
            assertEquals(1, f.webRequests.size)
            assertEquals(1, f.registrations)
            assertEquals(4, f.appRequests.size)
            for (request in f.appRequests) {
                assertEquals("334", request.url.queryParameter("device_id"))
                assertEquals("444", request.url.queryParameter("iid"))
                assertEquals("72232", request.url.queryParameter("version_code"))
                assertEquals("ttreq=anonymous", request.header("Cookie"))
                assertNotNull(request.header("x-medusa"))
                assertNotNull(request.header("x-gorgon"))
            }
            for (request in f.appRequests.drop(2)) {
                val type = request.url.queryParameter("tab_type")!!
                assertEquals("session-$type", request.url.queryParameter("search_id"))
                assertEquals("cursor-$type-0", request.url.queryParameter("passback"))
                assertEquals(type, request.url.queryParameter("offset"))
            }
        }
    }

    @Test
    fun `按内容类型回退时不会混用短剧和漫剧`() {
        val f = Fixture().apply { recover() }
        assertEquals(listOf("1900"), f.repo.searchAll("测试", type = ContentType.COMIC).items.map { it.id })
        assertEquals(listOf("1100"), f.repo.searchAll("测试", type = ContentType.SHORT).items.map { it.id })
        assertEquals(2, f.appRequests.size)
    }

    @Test
    fun `翻页过程中官网被拦截时要求用户从第一页重新搜索`() {
        val f = Fixture().apply { recover() }
        assertThrows(SearchSessionExpiredException::class.java) { f.repo.searchAll("测试", 2) }
        assertEquals(0, f.registrations)
        assertEquals(0, f.appRequests.size)
        assertEquals(2, f.repo.searchAll("测试").items.size)
        assertEquals(1, f.webRequests.size)
    }

    @Test
    fun `搜索接口失败不会被伪装成没有结果`() {
        for (body in listOf("", "invalid", """{"code":110001}""", """{"code":0}""")) {
            val f = Fixture()
            f.respond = { request ->
                if (request.url.host == "hongguoduanju.com") 444 to "denied" else 200 to body
            }
            assertThrows(SearchUnavailableException::class.java) { f.repo.searchAll("测试") }
            assertEquals(1, f.appRequests.size)
        }
    }

    @Test
    fun `取消请求不会继续触发匿名注册或下一个内容类型`() {
        val scope = RequestScope()
        val f = Fixture().apply { recover() }
        f.respond = { request ->
            if (request.url.host == "hongguoduanju.com") scope.cancel()
            444 to "denied"
        }
        assertThrows(IOException::class.java) { scope.run { f.repo.searchAll("测试") } }
        assertEquals(0, f.appRequests.size)
        assertEquals(0, f.registrations)
    }
}
