package org.locationlab.androidemulator.bridge

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

data class AndroidSdkPaths(
    val sdkRoot: Path,
    val adbExecutable: Path,
    val emulatorExecutable: Path?,
)

data class AdbDeviceEntry(
    val serial: String,
    val state: String,
    val product: String? = null,
    val model: String? = null,
    val device: String? = null,
    val transportId: String? = null,
) {
    val isEmulator: Boolean get() = serial.startsWith("emulator-")
    val isOnline: Boolean get() = state == "device"
}

data class PidDiscoveryRecord(
    val pid: Long,
    val serialPort: Int?,
    val grpcPort: Int?,
    val grpcToken: String?,
    val grpcJwksDir: String?,
    val grpcJwkActive: String?,
    val avdId: String?,
    val avdName: String?,
    val avdDir: String?,
    val cmdline: String?,
    val sourceFile: Path? = null,
) {
    val consoleSerial: String?
        get() = serialPort?.let { "emulator-$it" }

    override fun toString(): String =
        "PidDiscoveryRecord(pid=$pid, serial=$consoleSerial, grpcPort=$grpcPort, avdName=$avdName, grpcToken=<redacted>)"
}

data class DiscoveredEmulator(
    val identity: EmulatorIdentity,
    val discoveryRecord: PidDiscoveryRecord?,
    val adbDevice: AdbDeviceEntry?,
    val grpcToken: String?,
    val grpcJwksDir: String?,
) {
    override fun toString(): String =
        "DiscoveredEmulator(identity=$identity, hasToken=${!grpcToken.isNullOrBlank()}, hasJwks=${!grpcJwksDir.isNullOrBlank()})"
}

/**
 * Inspects live OS process start times to detect PID reuse and emulator restarts.
 */
fun interface ProcessInspector {
    /**
     * Returns the process start time in epoch milliseconds if the PID is alive, or null if not running.
     */
    fun processStartEpochMillis(pid: Long): Long?

    companion object {
        val SYSTEM = ProcessInspector { pid ->
            ProcessHandle.of(pid)
                .filter { it.isAlive }
                .flatMap { it.info().startInstant() }
                .map { it.toEpochMilli() }
                .orElse(null)
        }
    }
}

/**
 * Discovers the local Android SDK, running emulators from `adb devices -l`,
 * and `pid_*.ini` / `pid_*_info.ini` emulator discovery files.
 */
class AvdDiscovery(
    private val env: Map<String, String> = System.getenv(),
    private val osName: String = System.getProperty("os.name", ""),
    private val userHome: Path = Paths.get(System.getProperty("user.home", ".")),
    private val processInspector: ProcessInspector = ProcessInspector.SYSTEM,
    private val adbRunner: (List<String>, Long) -> SubprocessResult = SubprocessRunner.DEFAULT::run,
) {
    private val isWindows: Boolean = osName.contains("win", ignoreCase = true)
    private val isMac: Boolean = osName.contains("mac", ignoreCase = true)

    fun discoverSdk(): AndroidSdkPaths? {
        val candidates = buildList {
            env["ANDROID_SDK_ROOT"]?.takeIf { it.isNotBlank() }?.let { add(Paths.get(it)) }
            env["ANDROID_HOME"]?.takeIf { it.isNotBlank() }?.let { add(Paths.get(it)) }
            if (isMac) {
                add(userHome.resolve("Library/Android/sdk"))
            } else if (isWindows) {
                env["LOCALAPPDATA"]?.takeIf { it.isNotBlank() }?.let {
                    add(Paths.get(it).resolve("Android/Sdk"))
                }
                add(userHome.resolve("AppData/Local/Android/Sdk"))
            } else {
                add(userHome.resolve("Android/Sdk"))
            }
        }.distinct()

        val adbName = if (isWindows) "adb.exe" else "adb"
        val emuName = if (isWindows) "emulator.exe" else "emulator"

        for (root in candidates) {
            val adb = root.resolve("platform-tools").resolve(adbName)
            if (Files.isRegularFile(adb)) {
                val emu = root.resolve("emulator").resolve(emuName).takeIf { Files.isRegularFile(it) }
                return AndroidSdkPaths(sdkRoot = root, adbExecutable = adb, emulatorExecutable = emu)
            }
        }
        return null
    }

    fun discoveryDirectories(): List<Path> = buildList {
        env["ANDROID_EMULATOR_HOME"]?.takeIf { it.isNotBlank() }?.let {
            add(Paths.get(it).resolve("avd/running"))
        }
        if (isMac) {
            add(userHome.resolve("Library/Caches/TemporaryItems/avd/running"))
        } else if (isWindows) {
            env["LOCALAPPDATA"]?.takeIf { it.isNotBlank() }?.let {
                add(Paths.get(it).resolve("Temp/avd/running"))
            }
            add(userHome.resolve("AppData/Local/Temp/avd/running"))
        } else {
            env["XDG_RUNTIME_DIR"]?.takeIf { it.isNotBlank() }?.let {
                add(Paths.get(it).resolve("avd/running"))
            }
            env["XDG_CACHE_HOME"]?.takeIf { it.isNotBlank() }?.let {
                add(Paths.get(it).resolve("avd/running"))
            }
            add(userHome.resolve(".cache/avd/running"))
            env["ANDROID_AVD_HOME"]?.takeIf { it.isNotBlank() }?.let {
                add(Paths.get(it).resolve("running"))
            }
            val userName = env["USER"]?.takeIf { it.isNotBlank() } ?: System.getProperty("user.name", "user")
            add(Paths.get("/tmp/android-$userName/avd/running"))
            add(userHome.resolve(".android/avd/running"))
            val runUser = Paths.get("/run/user")
            if (Files.isDirectory(runUser)) {
                runCatching {
                    Files.list(runUser).use { stream ->
                        stream.filter { Files.isDirectory(it) }.forEach { uidDir ->
                            val candidate = uidDir.resolve("avd/running")
                            if (Files.isDirectory(candidate)) add(candidate)
                        }
                    }
                }
            }
        }
    }.distinct()

    fun discoverRunningEmulators(
        adbExecutable: String = discoverSdk()?.adbExecutable?.toString() ?: "adb",
        extraDiscoveryDirs: List<Path> = emptyList(),
        timeoutMs: Long = 5_000L,
    ): List<DiscoveredEmulator> {
        val adbOutput = runCatching {
            adbRunner(listOf(adbExecutable, "devices", "-l"), timeoutMs)
        }.getOrNull()

        val adbDevices = if (adbOutput != null && adbOutput.exitCode == 0) {
            parseAdbDevices(adbOutput.stdout).filter { it.isEmulator && it.isOnline }
        } else {
            emptyList()
        }

        val dirs = (extraDiscoveryDirs + discoveryDirectories()).distinct()
        val pidRecords = readDiscoveryRecords(dirs)
        return correlate(adbDevices, pidRecords)
    }

    fun readDiscoveryRecords(directories: List<Path>): List<PidDiscoveryRecord> {
        val byPid = linkedMapOf<Long, MutableMap<String, String>>()
        val sourceFiles = linkedMapOf<Long, Path>()

        for (dir in directories) {
            if (!Files.isDirectory(dir)) continue
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { file ->
                    val name = file.fileName.toString()
                    val pidMatch = PID_FILE_REGEX.matchEntire(name) ?: return@forEach
                    val pid = pidMatch.groupValues[1].toLongOrNull() ?: return@forEach
                    val content = runCatching { Files.readString(file) }.getOrNull() ?: return@forEach
                    val parsed = parseIniKeyValues(content)
                    val merged = byPid.getOrPut(pid) { linkedMapOf() }
                    merged.putAll(parsed)
                    sourceFiles.putIfAbsent(pid, file)
                }
            }
        }

        return byPid.mapNotNull { (pid, props) ->
            if (props.isEmpty()) return@mapNotNull null
            buildPidDiscoveryRecord(pid, props, sourceFiles[pid])
        }
    }

    fun correlate(
        adbDevices: List<AdbDeviceEntry>,
        pidRecords: List<PidDiscoveryRecord>,
    ): List<DiscoveredEmulator> {
        val adbBySerial = adbDevices.associateBy { it.serial }
        val results = mutableListOf<DiscoveredEmulator>()

        for (record in pidRecords) {
            val startEpoch = processInspector.processStartEpochMillis(record.pid) ?: continue
            val serial = record.consoleSerial ?: continue
            val adbEntry = adbBySerial[serial]
            val avdName = record.avdName?.takeIf { it.isNotBlank() }
                ?: record.avdId?.takeIf { it.isNotBlank() }
                ?: adbEntry?.device?.takeIf { it.isNotBlank() }
                ?: serial

            val identity = EmulatorIdentity(
                avdName = avdName,
                serial = serial,
                pid = record.pid,
                bootEpochMillis = startEpoch,
                avdPath = record.avdDir,
                grpcPort = record.grpcPort,
                grpcHost = "127.0.0.1",
            )
            results += DiscoveredEmulator(
                identity = identity,
                discoveryRecord = record,
                adbDevice = adbEntry,
                grpcToken = record.grpcToken,
                grpcJwksDir = record.grpcJwksDir,
            )
        }

        val matchedSerials = results.mapTo(mutableSetOf()) { it.identity.serial }
        for (adbEntry in adbDevices) {
            if (!adbEntry.isEmulator || !adbEntry.isOnline) continue
            if (adbEntry.serial in matchedSerials) continue
            val avdName = adbEntry.device?.takeIf { it.isNotBlank() } ?: adbEntry.serial
            val identity = EmulatorIdentity(
                avdName = avdName,
                serial = adbEntry.serial,
                pid = 1L,
                bootEpochMillis = 0L,
                grpcPort = null,
                grpcHost = "127.0.0.1",
            )
            results += DiscoveredEmulator(
                identity = identity,
                discoveryRecord = null,
                adbDevice = adbEntry,
                grpcToken = null,
                grpcJwksDir = null,
            )
        }

        return results.sortedBy { it.identity.serial }
    }

    companion object {
        private val PID_FILE_REGEX = Regex("^pid_(\\d+)(?:_info)?\\.ini$")

        fun parseAdbDevices(output: String): List<AdbDeviceEntry> {
            return output.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") }
                .mapNotNull { line ->
                    val tokens = line.split(Regex("\\s+"))
                    if (tokens.size < 2) return@mapNotNull null
                    val serial = tokens[0]
                    val state = tokens[1]
                    val kv = tokens.drop(2).mapNotNull { token ->
                        val idx = token.indexOf(':')
                        if (idx > 0 && idx < token.lastIndex) {
                            token.substring(0, idx) to token.substring(idx + 1)
                        } else {
                            null
                        }
                    }.toMap()
                    AdbDeviceEntry(
                        serial = serial,
                        state = state,
                        product = kv["product"],
                        model = kv["model"],
                        device = kv["device"],
                        transportId = kv["transport_id"],
                    )
                }
                .toList()
        }

        fun parseIniKeyValues(content: String): Map<String, String> {
            val map = linkedMapOf<String, String>()
            content.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return@forEach
                val idx = line.indexOf('=')
                if (idx <= 0) return@forEach
                val key = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim()
                if (key.isNotEmpty()) {
                    map[key] = value
                }
            }
            return map
        }

        fun buildPidDiscoveryRecord(
            pid: Long,
            props: Map<String, String>,
            sourceFile: Path? = null,
        ): PidDiscoveryRecord {
            val serialPort = props["port.serial"]?.toIntOrNull()
            val grpcPort = props["grpc.port"]?.toIntOrNull()?.takeIf { it in 1..65535 }
            return PidDiscoveryRecord(
                pid = pid,
                serialPort = serialPort,
                grpcPort = grpcPort,
                grpcToken = props["grpc.token"]?.takeIf { it.isNotBlank() },
                grpcJwksDir = props["grpc.jwks"]?.takeIf { it.isNotBlank() },
                grpcJwkActive = props["grpc.jwk_active"]?.takeIf { it.isNotBlank() },
                avdId = props["avd.id"]?.takeIf { it.isNotBlank() },
                avdName = props["avd.name"]?.takeIf { it.isNotBlank() },
                avdDir = props["avd.dir"]?.takeIf { it.isNotBlank() },
                cmdline = props["cmdline"]?.takeIf { it.isNotBlank() },
                sourceFile = sourceFile,
            )
        }
    }
}

data class SubprocessResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
)

fun interface SubprocessRunner {
    fun run(command: List<String>, timeoutMs: Long): SubprocessResult

    companion object {
        val DEFAULT = SubprocessRunner { command, timeoutMs ->
            require(command.isNotEmpty())
            require(timeoutMs > 0L)
            val pb = ProcessBuilder(command)
            val process = pb.start()
            val stdoutBuf = StringBuilder()
            val stderrBuf = StringBuilder()

            val outThread = Thread {
                process.inputStream.bufferedReader().use { reader ->
                    reader.forEachLine { line -> stdoutBuf.appendLine(line) }
                }
            }.apply { isDaemon = true; start() }

            val errThread = Thread {
                process.errorStream.bufferedReader().use { reader ->
                    reader.forEachLine { line -> stderrBuf.appendLine(line) }
                }
            }.apply { isDaemon = true; start() }

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                killProcessTree(process)
                outThread.join(250L)
                errThread.join(250L)
                return@SubprocessRunner SubprocessResult(
                    exitCode = -1,
                    stdout = stdoutBuf.toString(),
                    stderr = stderrBuf.toString(),
                    timedOut = true,
                )
            }
            outThread.join(500L)
            errThread.join(500L)
            SubprocessResult(
                exitCode = process.exitValue(),
                stdout = stdoutBuf.toString(),
                stderr = stderrBuf.toString(),
                timedOut = false,
            )
        }

        fun killProcessTree(process: Process) {
            runCatching {
                process.descendants().forEach { descendant ->
                    runCatching { descendant.destroyForcibly() }
                }
            }
            runCatching { process.destroyForcibly() }
            runCatching { process.waitFor(500L, TimeUnit.MILLISECONDS) }
        }
    }
}
