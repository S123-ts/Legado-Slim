package io.legado.app.config

import io.legado.app.data.entities.AutoTaskRule
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonArray
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoTaskPersistenceContractTest {

    @Test
    fun `automatic task backup json preserves every persisted field`() {
        val rule = AutoTaskRule(
            id = "task-id",
            name = "task-name",
            enable = false,
            cron = "1 2 3 4 5",
            loginUrl = "https://example.com/login",
            loginUi = "login-ui",
            loginCheckJs = "login-check",
            comment = "comment",
            script = "script",
            header = "header",
            jsLib = "library",
            concurrentRate = "2/1000",
            enabledCookieJar = false,
            customOrder = 7,
            lastRunAt = 8L,
            lastResult = "result",
            lastError = "error",
            lastLog = "log",
        )

        val restored = GSON.fromJsonArray<AutoTaskRule>(GSON.toJson(listOf(rule)))
            .getOrThrow()
            .single()

        assertEquals(rule, restored)
    }
}
