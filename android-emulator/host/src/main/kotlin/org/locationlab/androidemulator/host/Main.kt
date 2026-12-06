package org.locationlab.androidemulator.host

import kotlinx.coroutines.runBlocking
import org.locationlab.androidemulator.bridge.AdbConsoleAdapter
import org.locationlab.androidemulator.bridge.AvdDiscovery
import org.locationlab.androidemulator.bridge.ControllerGrpcAdapter
import org.locationlab.androidemulator.bridge.EmulatorAuthMode
import org.locationlab.androidemulator.bridge.EmulatorAuthentication
import org.locationlab.androidemulator.bridge.EmulatorEndpoint
import org.locationlab.androidemulator.bridge.EmulatorTransport
import org.locationlab.androidemulator.routing.OfflineFixtureRoutingProvider
import java.io.Closeable
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * OS-level single-owner lock per AVD backed by [FileChannel.tryLock].
 */
class AvdOwnerLock private constructor(
    val lockFile: Path,
    private val channel: FileChannel,
    private val lock: FileLock,
) : Closeable {

    override fun close() {
        runCatching { lock.release() }
        runCatching { channel.close() }
    }

    companion object {
        fun tryAcquire(locksDir: Path, avdKey: String): AvdOwnerLock? {
            Files.createDirectories(locksDir)
            val hash = MessageDigest.getInstance("SHA-256")
                .digest(avdKey.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(16)
            val lockFile = locksDir.resolve("avd-$hash.lock")
            val channel = FileChannel.open(
                lockFile,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
            )
            val lock = try {
                channel.tryLock()
            } catch (_: Exception) {
                null
            }
            if (lock == null) {
                runCatching { channel.close() }
                return null
            }
            return AvdOwnerLock(lockFile, channel, lock)
        }
    }
}

fun defaultHostDataDir(): Path {
    val home = System.getProperty("user.home", ".")
    return Paths.get(home, ".locationlab", "android-emulator")
}

fun main(args: Array<String>) {
    val command = args.firstOrNull()?.lowercase() ?: "help"
    val dataDir = defaultHostDataDir()
    val discovery = AvdDiscovery()

    when (command) {
        "discover" -> {
            val sdk = discovery.discoverSdk()
            println("Android SDK: ${sdk?.sdkRoot ?: "not found"}")
            val running = discovery.discoverRunningEmulators()
            if (running.isEmpty()) {
                println("Running emulators: none")
            } else {
                running.forEach { emu ->
                    println("AVD=${emu.identity.avdName} serial=${emu.identity.serial} pid=${emu.identity.pid} grpcPort=${emu.identity.grpcPort ?: "none"}")
                }
            }
        }
        "status" -> {
            val journal = RecoveryJournal(dataDir.resolve("recovery-journal.json"))
            val record = journal.load()
            if (record == null) {
                println("Host status: idle (no recovery journal record)")
            } else {
                println(
                    "Host status: journalStatus=${record.status} unresolved=${record.unresolved} " +
                        "avd=${record.emulatorIdentity.avdName} session=${record.sessionIdentity.sessionId}",
                )
            }
        }
        "diagnostics" -> {
            val sdk = discovery.discoverSdk()
            val journal = RecoveryJournal(dataDir.resolve("recovery-journal.json"))
            println("LocationLab Android Emulator Host Diagnostics")
            println("  Data dir: $dataDir")
            println("  SDK root: ${sdk?.sdkRoot ?: "not found"}")
            println("  Unresolved restore: ${journal.hasUnresolvedRestore()}")
            println("  Discovery roots: ${discovery.discoveryDirectories().joinToString()}")
        }
        "restore" -> {
            val journal = RecoveryJournal(dataDir.resolve("recovery-journal.json"))
            val record = journal.load()
            if (record == null || !record.unresolved) {
                println("No unresolved session requires restoration.")
                return
            }
            println("Restore requested for AVD=${record.emulatorIdentity.avdName} session=${record.sessionIdentity.sessionId}.")
            println("Connect to running emulator ${record.emulatorIdentity.serial} to execute restore transaction.")
        }
        "start" -> {
            val running = discovery.discoverRunningEmulators()
            if (running.isEmpty()) {
                println("No running Android Emulator AVDs discovered. Start an AVD first.")
                return
            }
            val target = running.first()
            val ownerLock = AvdOwnerLock.tryAcquire(dataDir.resolve("locks"), target.identity.avdName)
            if (ownerLock == null) {
                println("Another LocationLab host already owns AVD '${target.identity.avdName}'.")
                return
            }
            val shutdownHook = Thread {
                runCatching { ownerLock.close() }
            }
            Runtime.getRuntime().addShutdownHook(shutdownHook)
            runBlocking {
                val journal = RecoveryJournal(dataDir.resolve("recovery-journal.json"))
                val gpxRepo = GpxLibraryRepository(dataDir.resolve("gpx-library"))
                val bootstrap = ControllerBootstrap()
                val routingProvider = OfflineFixtureRoutingProvider(allowSyntheticGridFallback = true)
                val grpcPort = target.identity.grpcPort
                val transport: EmulatorTransport = if (grpcPort != null && !target.grpcToken.isNullOrBlank()) {
                    val endpoint = EmulatorEndpoint("127.0.0.1", grpcPort)
                    val auth = EmulatorAuthentication(
                        endpoint = endpoint,
                        mode = EmulatorAuthMode.STATIC_BEARER_TOKEN,
                        staticBearerToken = target.grpcToken,
                    )
                    ControllerGrpcAdapter(endpoint, auth)
                } else {
                    AdbConsoleAdapter(serial = target.identity.serial)
                }
                val coordinator = SessionCoordinator(
                    scope = this,
                    transport = transport,
                    journal = journal,
                    gpxRepository = gpxRepo,
                    timelineCompiler = SimulationCoreTimelineCompiler(routingProvider = routingProvider),
                    routingGateway = RoutingHostGateway(routingProvider = routingProvider, searchProvider = routingProvider),
                )
                val controlServer = ControlServer(
                    scope = this,
                    coordinator = coordinator,
                    bootstrap = bootstrap,
                )
                val port = controlServer.start()
                println(
                    EmulatorAuthentication.redactSecrets(
                        "LocationLab host lock acquired for AVD=${target.identity.avdName} " +
                            "serial=${target.identity.serial} controlPort=$port " +
                            "unresolved=${journal.hasUnresolvedRestore()} " +
                            "fingerprint=${bootstrap.helperCertificateSha256.take(12)}...",
                    ),
                )
                controlServer.close()
                transport.close()
                gpxRepo.close()
            }
            ownerLock.close()
        }
        else -> {
            println("LocationLab emulator host. Usage: host <start|status|restore|discover|diagnostics>")
        }
    }
}
