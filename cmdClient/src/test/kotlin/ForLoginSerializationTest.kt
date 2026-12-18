package com.moshy.drugcalc.cmdclient

import com.moshy.drugcalc.cmdclient.states.ForLogin
import com.moshy.drugcalc.types.login.UserRequest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

internal class ForLoginSerializationTest {
    @Test
    fun `saved login round trips through serialization`() {
        val login = UserRequest("alice", "hunter2")
        val original = ForLogin().apply { this.login = login }

        val json = Json.encodeToString(original)
        val restored = Json.decodeFromString<ForLogin>(json)

        assertEquals(login, restored.login)
    }
}
