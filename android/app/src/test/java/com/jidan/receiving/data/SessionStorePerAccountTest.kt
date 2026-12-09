package com.jidan.receiving.data

import com.jidan.receiving.core.Jin
import com.jidan.receiving.core.Pick
import com.jidan.receiving.core.Session
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 草稿按账号分开存（多租户方案 8.2）。 */
class SessionStorePerAccountTest {
    private val dir: File = Files.createTempDirectory("drafts").toFile()

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun draft(farmer: String) = Session(
        batchNo = "SG20261209-1",
        farmer = Pick(1, farmer), product = Pick(2, "粉蛋"), spec = Pick(3, "360枚/箱"), warehouse = Pick(4, "1号仓库"),
    ).addManual(Jin.of(46.0))

    @Test
    fun anotherAccountDoesNotSeeTheDraftAndTheOwnerKeepsIt() {
        SessionStore.of(dir, OWNER).save(draft("李四"))

        assertNull(SessionStore.of(dir, OTHER).load())
        SessionStore.of(dir, OTHER).save(draft("王秀英"))
        SessionStore.of(dir, OTHER).clear()

        assertEquals("李四", SessionStore.of(dir, OWNER).load()?.farmer?.name)
        assertEquals(SessionStore.of(dir, OWNER), SessionStore.of(dir, OWNER))
        assertTrue(SessionStore.of(dir, OWNER) != SessionStore.of(dir, OTHER))
    }

    @Test
    fun draftLeftByTheOldVersionGoesToTheFirstAccountThatOpensItsDrafts() {
        // 旧版本把草稿存在一个不分账号的文件里
        File(dir, "receiving_draft.json").writeText(draft("李四").toJson())

        assertEquals("李四", SessionStore.of(dir, OWNER).load()?.farmer?.name)
        assertFalse(SessionStore.of(dir, OTHER).exists())
        assertEquals("李四", SessionStore.of(dir, OWNER).load()?.farmer?.name)
    }

    private companion object {
        const val OWNER = "13700001111"
        const val OTHER = "13900001111"
    }
}
