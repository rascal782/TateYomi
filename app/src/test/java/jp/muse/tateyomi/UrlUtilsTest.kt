package jp.muse.tateyomi
import org.junit.Assert.assertEquals
import org.junit.Test
class UrlUtilsTest {
    @Test fun addsHttps() { assertEquals("https://example.com/x", UrlUtils.normalize("example.com/x")) }
    @Test fun keepsHttps() { assertEquals("https://a.jp/", UrlUtils.normalize("https://a.jp/")) }
}
