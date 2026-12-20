package io.cobalt.profiles

import androidx.datastore.core.DataStoreFactory
import app.cash.turbine.test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DataStoreProfileRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val home = Profile(id = "a", name = "Home", portalUrl = "http://h/c/", mac = "00:1A:79:00:00:01")
    private val cabin = Profile(id = "b", name = "Cabin", portalUrl = "http://c/c/", mac = "00:1A:79:00:00:02")

    private fun repo(scope: CoroutineScope, file: File = File(tmp.root, "p.json")) =
        DataStoreProfileRepository(DataStoreFactory.create(ProfileStoreSerializer, scope = scope) { file })

    @Test
    fun `save, replace, delete`() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val r = repo(scope)
        r.profiles.test {
            assertEquals(emptyList<Profile>(), awaitItem())
            r.save(home)
            assertEquals(listOf(home), awaitItem())
            r.save(cabin)
            assertEquals(listOf(home, cabin), awaitItem())
            r.save(home.copy(name = "House"))
            assertEquals(listOf("House", "Cabin"), awaitItem().map { it.name })
            r.delete("a")
            assertEquals(listOf(cabin), awaitItem())
        }
        scope.cancel()
    }

    @Test
    fun `endpoint and last channel stick to their profile`() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val r = repo(scope)
        r.save(home); r.save(cabin)
        r.setResolvedEndpoint("a", "http://h/portal.php")
        r.setLastChannel("b", "42")
        r.setLastChannel("nobody", "1")
        assertEquals("http://h/portal.php", r.get("a")?.resolvedEndpoint)
        assertNull(r.get("a")?.lastChannelId)
        assertEquals("42", r.get("b")?.lastChannelId)
        scope.cancel()
    }

    @Test
    fun `last opened forgets a deleted profile`() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val r = repo(scope)
        r.save(home)
        r.setLastOpened("a")
        assertEquals("a", r.lastOpenedId.first())
        r.delete("a")
        assertNull(r.lastOpenedId.first())
        scope.cancel()
    }

    @Test
    fun `survives a restart`() = runTest {
        val file = File(tmp.root, "keep.json")
        val first = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        repo(first, file).save(home)
        first.cancel()
        val second = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        assertEquals(listOf(home), repo(second, file).profiles.first())
        second.cancel()
    }
}
