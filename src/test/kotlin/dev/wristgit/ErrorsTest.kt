package dev.wristgit

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class ErrorsTest {
    companion object {
        init { TestTexts.install() }
    }

    @Test fun mapsNetworkFailuresToChineseHints() {
        assertEquals("无法连接网络，请检查网络后重试", userMessage(UnknownHostException("api.github.com")))
        assertEquals("请求超时，请稍后重试", userMessage(SocketTimeoutException("timeout")))
        assertEquals("无法连接服务器，请检查网络后重试", userMessage(ConnectException("refused")))
        assertEquals("无法完成请求，请检查网络后重试", userMessage(IOException("unexpected end of stream")))
        assertEquals("请求失败，请稍后重试", userMessage(IOException()))
    }

    @Test fun mapsHttpStatusCodes() {
        assertEquals("登录已失效，请重新登录", userMessage(GitHub.Unauthorized()))
        assertEquals("内容不存在或无权访问", userMessage(GitHub.NotFound()))
        assertEquals("访问受限，请稍后再试", userMessage(IOException("GitHub HTTP 403")))
        assertEquals("访问受限，请稍后再试", userMessage(IOException("GitHub HTTP 429")))
        assertEquals("内容已变更，请刷新后重试", userMessage(IOException("GitHub HTTP 409")))
        assertEquals("请求未通过校验，请检查输入", userMessage(IOException("GitHub HTTP 422")))
        assertEquals("GitHub 服务暂时不可用，请稍后重试", userMessage(IOException("GitHub HTTP 503")))
        assertEquals("请求失败（HTTP 418），请稍后重试", userMessage(IOException("GitHub HTTP 418")))
    }

    @Test fun keepsChineseMessagesFromRelayAndWrites() {
        assertEquals("加速线路访问令牌无效", userMessage(IOException("加速线路访问令牌无效")))
        assertEquals("内容已变更，请刷新后再试", userMessage(changeFailure(409)))
        assertEquals("权限不足、访问受限或目标不存在，请检查令牌权限", userMessage(changeFailure(403)))
    }

    @Test fun distinguishesDefiniteRejectionFromUnknownResult() {
        assertTrue(definiteFailure(changeFailure(403)))
        assertTrue(definiteFailure(changeFailure(409)))
        assertTrue(definiteFailure(changeFailure(422)))
        assertTrue(definiteFailure(changeFailure(429)))
        assertFalse(definiteFailure(changeFailure(408)))
        assertFalse(definiteFailure(changeFailure(500)))
        assertFalse(definiteFailure(SocketTimeoutException("timeout")))
        assertFalse(definiteFailure(IOException("connection reset")))
        assertTrue(definiteFailure(IssueRejected("此仓库未开启 Issue")))
        assertFalse(definiteFailure(IOException("未确认发布结果（HTTP 503）")))
    }
}
