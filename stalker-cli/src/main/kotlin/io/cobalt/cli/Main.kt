package io.cobalt.cli

import io.cobalt.stalker.DeviceIdentity
import io.cobalt.stalker.MacAddress
import io.cobalt.stalker.OkHttpTransport
import io.cobalt.stalker.PortalConfig
import io.cobalt.stalker.Redact
import io.cobalt.stalker.StalkerPortal
import io.cobalt.stalker.portalError
import kotlinx.coroutines.runBlocking
import java.util.TimeZone
import kotlin.system.exitProcess

/**
 * Logs in to a portal, lists the genres and the first channels, and asks for
 * one stream link — the protocol end to end, with no TV in the way.
 */
fun main(args: Array<String>) = runBlocking {
    if (args.size < 2) {
        System.err.println("usage: stalker-cli <portal-url> <mac> [model]")
        exitProcess(2)
    }
    val mac = MacAddress.parse(args[1]) ?: run {
        System.err.println("not a MAC address: ${args[1]}")
        exitProcess(2)
    }
    val identity = DeviceIdentity(
        mac = mac,
        model = args.getOrNull(2) ?: DeviceIdentity.DEFAULT_MODEL,
        timezone = TimeZone.getDefault().id,
    )
    val portal = StalkerPortal(PortalConfig(args[0], identity), OkHttpTransport(), log = { System.err.println("· ${Redact.text(it)}") })

    val opened = portal.open()
    val account = opened.getOrElse { fail("login", opened.portalError()) }
    println("logged in at ${account.endpoint} (watchdog ${account.watchdogTimeoutSeconds}s)")

    val genres = portal.genres().getOrElse { fail("genres", Result.failure<Unit>(it).portalError()) }
    println("${genres.size} genres: ${genres.take(8).joinToString { it.title }}")

    val channels = portal.channels().getOrElse { fail("channels", Result.failure<Unit>(it).portalError()) }
    println("${channels.size} channels")
    channels.take(10).forEach { println("  ${it.number.toString().padStart(4)}  ${it.name}") }

    val first = channels.firstOrNull() ?: return@runBlocking
    portal.streamUrl(first).fold(
        onSuccess = { println("stream for ${first.name}: ${Redact.url(it.url)}") },
        onFailure = { println("stream for ${first.name} failed: ${Result.failure<Unit>(it).portalError()}") },
    )
    portal.shortEpg(first.id).getOrNull()?.forEach { println("  epg: ${it.title}") }
    portal.close()
}

private fun fail(step: String, error: Any?): Nothing {
    System.err.println("$step failed: $error")
    exitProcess(1)
}
