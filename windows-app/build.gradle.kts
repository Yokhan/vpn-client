import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.gradle.language.jvm.tasks.ProcessResources
import org.gradle.api.tasks.Sync
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.net.URI
import java.security.MessageDigest

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":shared-domain"))
    implementation(project(":shared-ui"))
    implementation(project(":windows-service"))
    implementation(compose.desktop.currentOs)
    implementation(compose.foundation)
    implementation(compose.material3)
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("net.java.dev.jna:jna-platform:5.19.0")
    testImplementation(kotlin("test"))
}

val defaultRuntimeDir = rootProject.projectDir.parentFile
    .resolve("YokhanIndependentVPN")
    .resolve(".tmp")
    .resolve("sing-box")
    .resolve("sing-box-1.13.12-windows-amd64")

val windowsRuntimeDir = providers.environmentVariable("YOKHAN_SING_BOX_DIR")
    .map { file(it) }
    .orElse(defaultRuntimeDir)
val windowsPackageVersion = "1.11.0"
val windowsUpdateSignerSha1 = providers.environmentVariable("GATES_WINDOWS_UPDATE_SIGNER_SHA1").orElse("")
val winswVersion = "2.12.0"
val winswSha256 = "05b82d46ad331cc16bdc00de5c6332c1ef818df8ceefcd49c726553209b3a0da"
val winswFile = layout.buildDirectory.file("winsw/Gates.Service.exe")
val serviceFatJarFile = rootProject.layout.projectDirectory
    .file("windows-service/build/libs/windows-service-all.jar")
val nativeAppResourcesRoot = layout.buildDirectory.dir("generated/native-app-resources")
val pinnedRuntimeHashes = mapOf(
    "sing-box.exe" to "64b1dfaed6fa758295233fd0bec8b32cf2115f29773adbf38e0f026c3c7986f2",
    "libcronet.dll" to "c7434cfa93c3041321dd19111c4de6c52b8a9531a65661ba45425d3c51ec69e2",
    "LICENSE" to "bb3805862b583aee73ad6f7805ec634747a37257a637a3069857843f05ea589c",
    "xray.exe" to "1ca7a2cf61ba2c5d20b21a80d405b57933939751081cb289f07bd8ddf7cc3185",
)

val verifyPinnedWindowsRuntime by tasks.registering {
    val runtimeFiles = pinnedRuntimeHashes.keys.map { name -> windowsRuntimeDir.map { File(it, name) } }
    inputs.files(runtimeFiles)
    doLast {
        pinnedRuntimeHashes.forEach { (name, expectedHash) ->
            val file = File(windowsRuntimeDir.get(), name)
            check(file.isFile) { "Pinned Windows runtime file is missing: $name" }
            val actualHash = MessageDigest.getInstance("SHA-256")
                .digest(file.readBytes())
                .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
            check(actualHash == expectedHash) { "Pinned Windows runtime SHA-256 mismatch: $name" }
        }
        val xrayPinFile = File(windowsRuntimeDir.get(), "xray.sha256")
        check(xrayPinFile.isFile) { "Pinned Windows runtime file is missing: xray.sha256" }
        val xrayPin = xrayPinFile.readText(Charsets.US_ASCII).trim().lowercase()
        check(xrayPin == pinnedRuntimeHashes.getValue("xray.exe")) {
            "xray.sha256 must contain the pinned xray.exe SHA-256"
        }
    }
}

val downloadPinnedWinSw by tasks.registering {
    outputs.file(winswFile)
    doLast {
        val target = winswFile.get().asFile
        target.parentFile.mkdirs()
        if (!target.isFile) {
            URI("https://github.com/winsw/winsw/releases/download/v$winswVersion/WinSW-x64.exe")
                .toURL()
                .openStream()
                .use { input -> target.outputStream().use(input::copyTo) }
        }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(target.readBytes())
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
        check(digest == winswSha256) { "Pinned WinSW SHA-256 mismatch" }
    }
}

tasks.named<ProcessResources>("processResources") {
    dependsOn(":windows-service:fatJar", downloadPinnedWinSw, verifyPinnedWindowsRuntime)
    from(windowsRuntimeDir) {
        include("sing-box.exe", "libcronet.dll", "LICENSE", "xray.exe", "xray.sha256", "LICENSE-Xray-core")
        into("yokhan-runtime/windows")
    }
    from(serviceFatJarFile) {
        into("gates-service")
        rename { "Gates.Service.jar" }
    }
    from(winswFile) {
        into("gates-service")
    }
    from(rootProject.file("windows-service/src/main/resources/Gates.Service.xml")) {
        into("gates-service")
    }
    from(rootProject.file("shared/ui/src/desktopMain/resources/native/windows/gates_shuttle_3d.dll")) {
        into("native/windows")
    }
}

val prepareGatesNativeResources by tasks.registering(Sync::class) {
    dependsOn(":windows-service:fatJar", downloadPinnedWinSw, verifyPinnedWindowsRuntime)
    into(nativeAppResourcesRoot.map { it.dir("windows") })
    from(windowsRuntimeDir) {
        include("sing-box.exe", "libcronet.dll", "LICENSE", "xray.exe", "xray.sha256", "LICENSE-Xray-core")
        into("yokhan-runtime/windows")
    }
    from(serviceFatJarFile) {
        into("gates-service")
        rename { "Gates.Service.jar" }
    }
    from(winswFile) {
        into("gates-service")
    }
    from(rootProject.file("windows-service/src/main/resources/Gates.Service.xml")) {
        into("gates-service")
    }
    from(rootProject.file("shared/ui/src/desktopMain/resources/native/windows/gates_shuttle_3d.dll")) {
        into("native/windows")
    }
}

tasks.configureEach {
    if (name == "prepareAppResources") {
        dependsOn(prepareGatesNativeResources)
    }
}

val forbiddenWindowsUiStylePatterns = listOf(
    Regex("""\bColor\s*\(\s*0x[0-9A-Fa-f_]+"""),
    Regex("""\bColor\s*\(\s*\d+\s*,"""),
    Regex("""java\.awt\.Color\s*(?:\(|\.)"""),
)

val forbiddenMojibakeMarkers = listOf(
    "\u0420\u201C",
    "\u0420\u045F",
    "\u0420\u045B",
    "\u0420\u2019",
    "\u0420\u0455",
    "\u0421\u201A",
    "\u0421\u0402",
    "\u0421\u0403",
    "\u0421\u040F",
)

fun decodeUtf8Strict(file: File): String {
    val decoder = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return decoder.decode(ByteBuffer.wrap(file.readBytes())).toString()
}

tasks.register("checkWindowsUiUsesDesignTokens") {
    val kotlinFiles = fileTree("src/main/kotlin") {
        include("**/*.kt")
    }
    inputs.files(kotlinFiles)

    doLast {
        val offenders = kotlinFiles.files
            .sortedBy { it.path }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (forbiddenWindowsUiStylePatterns.any { it.containsMatchIn(line) }) {
                        "${file.relativeTo(projectDir)}:${index + 1}: ${line.trim()}"
                    } else {
                        null
                    }
                }
            }

        check(offenders.isEmpty()) {
            "Windows UI must use shared app design tokens/contracts, not hard-coded colors:\n" +
                offenders.joinToString(separator = "\n")
        }
    }
}

tasks.register("checkWindowsTextEncoding") {
    val textFiles = files(
        fileTree(projectDir) {
            include("src/main/kotlin/**/*.kt")
            include("src/test/kotlin/**/*.kt")
            include("src/main/jpackage/**/*.wxs")
            include("tools/**/*.ps1")
        },
        rootProject.fileTree("windows-service") {
            include("src/**/*.kt")
            include("src/**/*.xml")
            include("*.kts")
        },
        rootProject.file(".github/workflows/release.yml"),
        rootProject.projectDir.resolve("docs/windows-product-client-spec.md"),
    )
    inputs.files(textFiles)

    doLast {
        val offenders = mutableListOf<String>()

        textFiles.files
            .filter { it.isFile }
            .sortedBy { it.path }
            .forEach { file ->
                val bytes = file.readBytes()
                val relativePath = file.relativeToOrSelf(projectDir).path

                if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                    offenders += "$relativePath: UTF-8 BOM is not allowed"
                }

                val text = try {
                    decodeUtf8Strict(file)
                } catch (_: CharacterCodingException) {
                    offenders += "$relativePath: file must be valid UTF-8"
                    return@forEach
                }

                if (file.extension.equals("ps1", ignoreCase = true) && text.any { it.code > 127 }) {
                    offenders += "$relativePath: PowerShell scripts must stay ASCII-only for powershell.exe compatibility"
                }

                forbiddenMojibakeMarkers.firstOrNull { marker -> text.contains(marker) }?.let { marker ->
                    val lineNumber = text.lineSequence().indexOfFirst { line -> line.contains(marker) } + 1
                    offenders += "$relativePath:$lineNumber: probable mojibake marker detected"
                }
                if (text.contains('\uFFFD')) {
                    val lineNumber = text.lineSequence().indexOfFirst { line -> line.contains('\uFFFD') } + 1
                    offenders += "$relativePath:$lineNumber: Unicode replacement character detected"
                }
            }

        check(offenders.isEmpty()) {
            "Windows text files failed encoding checks:\n" + offenders.joinToString(separator = "\n")
        }
    }
}

tasks.register("checkWindowsReleaseMetadata") {
    val runtimeController = file("src/main/kotlin/com/yokhan/vpn/windows/WindowsRuntimeController.kt")
    inputs.file(runtimeController)

    doLast {
        val runtimeText = decodeUtf8Strict(runtimeController)
        check(runtimeText.contains("""private const val WINDOWS_APP_VERSION = "$windowsPackageVersion"""")) {
            "WINDOWS_APP_VERSION must match packageVersion $windowsPackageVersion"
        }
    }
}

tasks.register("checkGatesStaticGuards") {
    description = "Static anti-regression guards for CLI exit codes, installer SSOT version, upgrade service preservation, retired endpoints, and cancellation handling."
    val mainKt = file("src/main/kotlin/com/yokhan/vpn/windows/Main.kt")
    val bootstrapperCs = file("src/main/installer/GatesBootstrapper.cs")
    val bootstrapperManifest = file("src/main/installer/GatesBootstrapper.manifest")
    val mainWxs = file("src/main/jpackage/main.wxs")
    val installCmd = file("tools/GATES-install.cmd")
    val windowsKotlinFiles = fileTree("src/main/kotlin") {
        include("**/*.kt")
    }
    inputs.files(mainKt, bootstrapperCs, bootstrapperManifest, mainWxs, installCmd, windowsKotlinFiles)

    doLast {
        val mainKtText = decodeUtf8Strict(mainKt)
        val cliStart = mainKtText.indexOf("""args.firstOrNull() == "--cli"""")
            .takeIf { it >= 0 }
            ?: mainKtText.indexOf("runCli(")
        check(cliStart >= 0) { "Main.kt must contain --cli dispatch block" }
        val blockStart = mainKtText.indexOf('{', cliStart).takeIf { it >= 0 } ?: cliStart
        var braceDepth = 0
        var blockEnd = mainKtText.length
        for (i in blockStart until mainKtText.length) {
            when (mainKtText[i]) {
                '{' -> braceDepth++
                '}' -> {
                    braceDepth--
                    if (braceDepth == 0) {
                        blockEnd = i + 1
                        break
                    }
                }
            }
        }
        val cliBlock = mainKtText.substring(cliStart, blockEnd)
        check(!Regex("""Runtime\.getRuntime\(\)\.halt\s*\(\s*0\s*\)""").containsMatchIn(cliBlock)) {
            "Main.kt --cli dispatch must not call Runtime.getRuntime().halt(0); pass exitCode instead"
        }
        check(
            Regex("""Runtime\.getRuntime\(\)\.halt\s*\(\s*exitCode\s*\)""").containsMatchIn(cliBlock) ||
                Regex("""exitProcess\s*\(\s*exitCode\s*\)""").containsMatchIn(cliBlock),
        ) {
            "Main.kt --cli dispatch must propagate exitCode (e.g., Runtime.getRuntime().halt(exitCode))"
        }

        val staleVersionRegex = Regex("""(?<![0-9.])1\.9\.1(?:\.0)?(?![0-9.])""")
        val bootstrapperCsText = decodeUtf8Strict(bootstrapperCs)
        check(!staleVersionRegex.containsMatchIn(bootstrapperCsText)) {
            "GatesBootstrapper.cs must not hardcode stale 1.9.1 version literals; use @GATES_VERSION@ / @GATES_VERSION_4@"
        }
        check(bootstrapperCsText.contains("@GATES_VERSION@") && bootstrapperCsText.contains("@GATES_VERSION_4@")) {
            "GatesBootstrapper.cs must contain @GATES_VERSION@ and @GATES_VERSION_4@ placeholders"
        }

        val bootstrapperManifestText = decodeUtf8Strict(bootstrapperManifest)
        check(!staleVersionRegex.containsMatchIn(bootstrapperManifestText)) {
            "GatesBootstrapper.manifest must not hardcode stale 1.9.1 version literals; use @GATES_VERSION_4@"
        }
        check(bootstrapperManifestText.contains("@GATES_VERSION_4@")) {
            "GatesBootstrapper.manifest must contain @GATES_VERSION_4@ placeholder"
        }

        val mainWxsText = decodeUtf8Strict(mainWxs)
        check(Regex("""<Property\s+Id="GATES_KEEP_SERVICE"\s+Secure="yes"\s*/>""").containsMatchIn(mainWxsText)) {
            "main.wxs must declare <Property Id=\"GATES_KEEP_SERVICE\" Secure=\"yes\" />"
        }
        val expectedCleanupGuard = """REMOVE=&quot;ALL&quot; AND NOT UPGRADINGPRODUCTCODE AND NOT GATES_KEEP_SERVICE"""
        for (actionName in listOf("SetCleanupGatesOnUninstall", "CleanupGatesOnUninstall")) {
            val actionMatch = Regex("""<Custom\s+Action="$actionName"[^>]*>([^<]+)</Custom>""").find(mainWxsText)
            check(actionMatch != null) { "main.wxs is missing InstallExecuteSequence entry for $actionName" }
            val condition = actionMatch.groupValues[1].trim()
            check(condition == expectedCleanupGuard) {
                "main.wxs $actionName condition must be '$expectedCleanupGuard', found '$condition'"
            }
        }

        val msiUninstallLines = bootstrapperCsText.lines().mapIndexedNotNull { index, line ->
            if (Regex("""["']/x\b""").containsMatchIn(line)) {
                (index + 1) to line.trim()
            } else {
                null
            }
        }
        check(msiUninstallLines.isNotEmpty()) {
            "GatesBootstrapper.cs expected guarded /x fallback invocation was not found"
        }
        val unguardedBootstrapperUninstalls = msiUninstallLines.filter { (_, line) ->
            !line.contains("GATES_KEEP_SERVICE=1")
        }
        check(unguardedBootstrapperUninstalls.isEmpty()) {
            "GatesBootstrapper.cs must never invoke msiexec /x without GATES_KEEP_SERVICE=1:\n" +
                unguardedBootstrapperUninstalls.joinToString("\n") { (lineNo, text) -> "  line $lineNo: $text" }
        }

        val installCmdText = decodeUtf8Strict(installCmd)
        val unguardedCmdUninstalls = installCmdText.lines().mapIndexedNotNull { index, line ->
            if (line.contains("msiexec.exe") && Regex("""(?:'|")/x(?:'|")|\s/x\s""").containsMatchIn(line) && !line.contains("GATES_KEEP_SERVICE=1")) {
                "  line ${index + 1}: ${line.trim()}"
            } else {
                null
            }
        }
        check(unguardedCmdUninstalls.isEmpty()) {
            "GATES-install.cmd must never invoke msiexec /x without GATES_KEEP_SERVICE=1:\n" +
                unguardedCmdUninstalls.joinToString("\n")
        }

        val hardcodedDevPathOffenders = mutableListOf<String>()
        val retiredDomainOffenders = mutableListOf<String>()
        val swallowedCancellationOffenders = mutableListOf<String>()
        val ignoredCancellationRegex = Regex("""\bcatch\s*\(\s*_\s*:\s*(?:[\w.]+\.)?CancellationException\s*\)""")
        val ignoredInterruptedRegex = Regex("""\bcatch\s*\(\s*_\s*:\s*(?:[\w.]+\.)?InterruptedException\s*\)""")
        val throwKeywordRegex = Regex("""\bthrow\b""")

        windowsKotlinFiles.files
            .sortedBy { it.path }
            .forEach { file ->
                val relativePath = file.relativeTo(projectDir).path.replace('\\', '/')
                val text = decodeUtf8Strict(file)
                val lines = text.lines()

                lines.forEachIndexed { index, line ->
                    if (line.contains("YokhanIndependentVPN", ignoreCase = true)) {
                        hardcodedDevPathOffenders += "$relativePath:${index + 1}: ${line.trim()}"
                    }
                    if (
                        file.name != "WindowsEndpointMigration.kt" &&
                        line.contains("yokhanfitness.ru", ignoreCase = true) &&
                        !line.contains("// legacy-bootstrap-compat")
                    ) {
                        retiredDomainOffenders += "$relativePath:${index + 1}: ${line.trim()}"
                    }
                }

                ignoredCancellationRegex.findAll(text).forEach { match ->
                    val lineNo = text.substring(0, match.range.first).count { it == '\n' } + 1
                    swallowedCancellationOffenders += "$relativePath:$lineNo: ${lines.getOrElse(lineNo - 1) { match.value }.trim()}"
                }

                ignoredInterruptedRegex.findAll(text).forEach { match ->
                    val openBrace = text.indexOf('{', match.range.last)
                    val catchBody = if (openBrace >= 0) {
                        var depth = 0
                        var closeBrace = text.length
                        for (i in openBrace until text.length) {
                            when (text[i]) {
                                '{' -> depth++
                                '}' -> {
                                    depth--
                                    if (depth == 0) {
                                        closeBrace = i + 1
                                        break
                                    }
                                }
                            }
                        }
                        text.substring(openBrace, closeBrace)
                    } else {
                        ""
                    }
                    val restoresInterruptOrRethrows =
                        catchBody.contains("Thread.currentThread().interrupt()") ||
                            throwKeywordRegex.containsMatchIn(catchBody)
                    if (!restoresInterruptOrRethrows) {
                        val lineNo = text.substring(0, match.range.first).count { it == '\n' } + 1
                        swallowedCancellationOffenders += "$relativePath:$lineNo: ${lines.getOrElse(lineNo - 1) { match.value }.trim()}"
                    }
                }
            }

        check(hardcodedDevPathOffenders.isEmpty()) {
            "windows-app/src/main/kotlin must not contain hardcoded YokhanIndependentVPN developer paths:\n" +
                hardcodedDevPathOffenders.joinToString("\n")
        }
        check(retiredDomainOffenders.isEmpty()) {
            "windows-app/src/main/kotlin must not reference retired yokhanfitness.ru outside WindowsEndpointMigration.kt or // legacy-bootstrap-compat lines:\n" +
                retiredDomainOffenders.joinToString("\n")
        }
        check(swallowedCancellationOffenders.isEmpty()) {
            "windows-app/src/main/kotlin must not swallow CancellationException or InterruptedException with catch (_: ...):\n" +
                swallowedCancellationOffenders.joinToString("\n")
        }
    }
}

val forbiddenHubDownloadChannelTokens = listOf("/hub", "hub/gates")

tasks.register("checkWindowsNoHubDownloadChannel") {
    description = "Fails if the Windows PowerShell client, production config, or config example reference the retired Hub download channel."

    // The canonical Kotlin constant (GATES_DOWNLOAD_PAGE_URL) and legacy URL
    // migration are verified by WindowsEndpointMigrationTest; the migration
    // function must keep the legacy /hub/gates literals as its inputs, so those
    // are intentionally excluded from this substring scan.
    val windowsClientDir = providers.environmentVariable("GATES_WINDOWS_CLIENT_DIR")
        .map { file(it) }
        .orElse(rootProject.projectDir.parentFile.parentFile.resolve("YokhanIndependentVPN").resolve("windows-client"))

    doLast {
        val offenders = mutableListOf<String>()

        val scannedFiles = listOf(
            "app-config.json.example",
            "GATES.ps1",
            "runtime/app-config.json",
        ).map { relative -> File(windowsClientDir.get(), relative) }

        scannedFiles.filter { it.isFile }
            .sortedBy { it.path }
            .forEach { file ->
                file.readLines().forEachIndexed { index, line ->
                    if (forbiddenHubDownloadChannelTokens.any { line.contains(it) }) {
                        offenders += "${file.path}:${index + 1}: ${line.trim()}"
                    }
                }
            }

        check(offenders.isEmpty()) {
            "Windows production config and config examples must not reference the retired Hub download channel:\n" +
                offenders.joinToString(separator = "\n")
        }
    }
}

tasks.named("check") {
    dependsOn("checkWindowsUiUsesDesignTokens")
    dependsOn("checkWindowsTextEncoding")
    dependsOn("checkWindowsReleaseMetadata")
    dependsOn("checkGatesStaticGuards")
    dependsOn("checkWindowsNoHubDownloadChannel")
}

compose.desktop {
    application {
        mainClass = "com.yokhan.gates.windows.MainKt"
        jvmArgs("-Dgates.update.signer.sha1=${windowsUpdateSignerSha1.get()}")

        nativeDistributions {
            appResourcesRootDir.set(nativeAppResourcesRoot)
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            // Gson-backed persisted Kotlin models need Unsafe in the packaged runtime too.
            modules("java.net.http", "java.management", "jdk.unsupported", "jdk.httpserver", "jdk.jfr")
            packageName = "GATES"
            packageVersion = windowsPackageVersion
            vendor = "Yokhan"
            copyright = "Copyright (c) 2026 Yokhan (Igor Nazarov)"
            description = "GATES Windows client by Yokhan (Igor Nazarov)"
            windows {
                iconFile.set(project.file("src/main/resources/branding/gates.ico"))
                perUserInstall = false
                dirChooser = false
                shortcut = true
                menu = true
                menuGroup = "GATES"
                upgradeUuid = "33d7b058-0da8-4ada-9108-d4511da47b21"
            }
        }
    }
}

val jpackageTemplateDir = layout.projectDirectory.dir("src/main/jpackage")
val wixToolsetDir = rootProject.layout.buildDirectory.dir("wix311")

fun registerSelfHealingJPackageOverride(taskName: String, packageType: String, fileExtension: String) {
    tasks.named<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>(taskName) {
        dependsOn("createDistributable")
        inputs.dir(jpackageTemplateDir)
        doLast {
            val osName = System.getProperty("os.name").lowercase()
            if (!osName.contains("win")) return@doLast
            val appImageDir = layout.buildDirectory.dir("compose/binaries/main/app/GATES").get().asFile
            val outDir = destinationDir.get().asFile
            val targetInstaller = File(outDir, "GATES-$windowsPackageVersion.$fileExtension")
            if (targetInstaller.exists()) {
                check(targetInstaller.delete()) { "Could not replace $targetInstaller" }
            }
            val jpackageExe = File(System.getProperty("java.home"), "bin/jpackage.exe")
            val existingPath = System.getenv("PATH").orEmpty()
            val wixPath = wixToolsetDir.get().asFile.absolutePath
            val mergedPath = if (existingPath.isBlank()) wixPath else "$wixPath${File.pathSeparator}$existingPath"
            val result = project.exec {
                environment("PATH", mergedPath)
                commandLine(
                    jpackageExe.absolutePath,
                    "--type", packageType,
                    "--app-image", appImageDir.absolutePath,
                    "--name", "GATES",
                    "--app-version", windowsPackageVersion,
                    "--vendor", "Yokhan",
                    "--copyright", "Copyright (c) 2026 Yokhan (Igor Nazarov)",
                    "--description", "GATES Windows client by Yokhan (Igor Nazarov)",
                    "--icon", project.file("src/main/resources/branding/gates.ico").absolutePath,
                    "--resource-dir", jpackageTemplateDir.asFile.absolutePath,
                    "--dest", outDir.absolutePath,
                    "--win-menu",
                    "--win-menu-group", "GATES",
                    "--win-shortcut",
                    "--win-upgrade-uuid", "33d7b058-0da8-4ada-9108-d4511da47b21",
                )
            }
            result.assertNormalExitValue()
            check(targetInstaller.isFile) { "Missing repackaged installer: $targetInstaller" }
        }
    }
}

afterEvaluate {
    registerSelfHealingJPackageOverride("packageMsi", "msi", "msi")

    val bootstrapperSource = layout.projectDirectory.file("src/main/installer/GatesBootstrapper.cs").asFile
    val bootstrapperManifest = layout.projectDirectory.file("src/main/installer/GatesBootstrapper.manifest").asFile
    val generatedInstallerDir = layout.buildDirectory.dir("generated/installer")
    val brandIcon = project.file("src/main/resources/branding/gates.ico")
    val msiDir = layout.buildDirectory.dir("compose/binaries/main/msi")
    val windowsAssemblyVersion = if (windowsPackageVersion.count { it == '.' } == 2) {
        "$windowsPackageVersion.0"
    } else {
        windowsPackageVersion
    }

    tasks.named<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>("packageExe") {
        dependsOn("packageMsi")
        inputs.property("windowsPackageVersion", windowsPackageVersion)
        inputs.file(bootstrapperSource)
        inputs.file(bootstrapperManifest)
        inputs.file(brandIcon)
        inputs.dir(msiDir)
        doLast {
            val osName = System.getProperty("os.name").lowercase()
            if (!osName.contains("win")) return@doLast
            val msiFile = File(msiDir.get().asFile, "GATES-$windowsPackageVersion.msi")
            check(msiFile.isFile) { "Missing packaged MSI for self-healing EXE wrapper: $msiFile" }
            val outDir = destinationDir.get().asFile
            outDir.mkdirs()
            val targetInstaller = File(outDir, "GATES-$windowsPackageVersion.exe")
            if (targetInstaller.exists()) {
                check(targetInstaller.delete()) { "Could not replace $targetInstaller" }
            }
            val genDir = generatedInstallerDir.get().asFile
            genDir.mkdirs()
            val renderedSourceFile = File(genDir, "GatesBootstrapper.cs")
            val renderedManifestFile = File(genDir, "GatesBootstrapper.manifest")
            val renderedSource = decodeUtf8Strict(bootstrapperSource)
                .replace("@GATES_VERSION_4@", windowsAssemblyVersion)
                .replace("@GATES_VERSION@", windowsPackageVersion)
            check(!renderedSource.contains("@GATES_VERSION")) {
                "Unresolved @GATES_VERSION placeholder in generated GatesBootstrapper.cs"
            }
            renderedSourceFile.writeText(renderedSource, StandardCharsets.UTF_8)

            val renderedManifest = decodeUtf8Strict(bootstrapperManifest)
                .replace("@GATES_VERSION_4@", windowsAssemblyVersion)
                .replace("@GATES_VERSION@", windowsPackageVersion)
            check(!renderedManifest.contains("@GATES_VERSION")) {
                "Unresolved @GATES_VERSION placeholder in generated GatesBootstrapper.manifest"
            }
            renderedManifestFile.writeText(renderedManifest, StandardCharsets.UTF_8)

            val cscCandidates = listOf(
                File("C:\\Windows\\Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe"),
                File("C:\\Windows\\Microsoft.NET\\Framework\\v4.0.30319\\csc.exe"),
            )
            val cscExe = cscCandidates.firstOrNull { it.isFile }
                ?: error("Could not find .NET Framework v4 csc.exe to build self-healing GATES EXE installer.")
            val result = project.exec {
                commandLine(
                    cscExe.absolutePath,
                    "/nologo",
                    "/target:winexe",
                    "/platform:x64",
                    "/optimize+",
                    "/codepage:65001",
                    "/utf8output",
                    "/win32icon:${brandIcon.absolutePath}",
                    "/win32manifest:${renderedManifestFile.absolutePath}",
                    "/reference:System.dll",
                    "/reference:System.Drawing.dll",
                    "/reference:System.Windows.Forms.dll",
                    "/resource:${msiFile.absolutePath},GATES.msi",
                    "/out:${targetInstaller.absolutePath}",
                    renderedSourceFile.absolutePath,
                )
            }
            result.assertNormalExitValue()
            check(targetInstaller.isFile && targetInstaller.length() >= msiFile.length()) {
                "Self-healing EXE installer was not built properly: $targetInstaller"
            }
        }
    }
}
