import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_1_8)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_1_8)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared-domain"))
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.components.resources)
            implementation(compose.ui)
            implementation("com.google.zxing:core:3.3.3")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

android {
    namespace = "com.yokhan.gates.shared.ui"
    compileSdk = 35

    defaultConfig {
        minSdk = 21
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
}

val checkSharedUiDesignGuards = tasks.register("checkSharedUiDesignGuards") {
    description = "Static design-token, UTF-8 encoding, and localization anti-regression guards for shared UI."
    val commonMainKotlinFiles = fileTree("src/commonMain") {
        include("**/*.kt")
    }
    val formKitFile = file("src/commonMain/kotlin/com/yokhan/vpn/shared/ui/form/YokhanFormKit.kt")
    val routeKitFile = file("src/commonMain/kotlin/com/yokhan/gates/shared/ui/route/YokhanRouteKit.kt")
    inputs.files(commonMainKotlinFiles, formKitFile, routeKitFile)

    doLast {
        val encodingOffenders = mutableListOf<String>()
        val paletteOffenders = mutableListOf<String>()
        val hardcodedFormLabelOffenders = mutableListOf<String>()
        val forbiddenRawPaletteRegex = Regex("""\b(?:YokhanRed|YokhanGreen)\b""")
        val forbiddenFormLiterals = listOf(
            "\"LOADING...\"",
            "\"SAVING...\"",
            "\"SAVE\"",
            "\"APPLY\"",
            "\"CANCEL\"",
            "\"RESET\"",
        )

        commonMainKotlinFiles.files
            .sortedBy { it.path }
            .forEach { file ->
                val relativePath = file.relativeTo(projectDir).path.replace('\\', '/')
                val bytes = file.readBytes()
                if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                    encodingOffenders += "$relativePath: UTF-8 BOM is not allowed"
                }
                val text = try {
                    StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes))
                        .toString()
                } catch (_: CharacterCodingException) {
                    encodingOffenders += "$relativePath: file must be valid UTF-8"
                    return@forEach
                }
                if (text.contains('\uFFFD')) {
                    val lineNo = text.lineSequence().indexOfFirst { it.contains('\uFFFD') } + 1
                    encodingOffenders += "$relativePath:$lineNo: Unicode replacement character (\\uFFFD) detected"
                }
            }

        listOf(formKitFile, routeKitFile).forEach { file ->
            check(file.isFile) { "Expected shared-ui source file is missing: ${file.relativeTo(projectDir).path}" }
            val relativePath = file.relativeTo(projectDir).path.replace('\\', '/')
            file.readLines(StandardCharsets.UTF_8).forEachIndexed { index, line ->
                if (forbiddenRawPaletteRegex.containsMatchIn(line)) {
                    paletteOffenders += "$relativePath:${index + 1}: ${line.trim()}"
                }
            }
        }

        val formKitRelPath = formKitFile.relativeTo(projectDir).path.replace('\\', '/')
        formKitFile.readLines(StandardCharsets.UTF_8).forEachIndexed { index, line ->
            val matchedLiteral = forbiddenFormLiterals.firstOrNull { line.contains(it) }
            if (matchedLiteral != null) {
                hardcodedFormLabelOffenders += "$formKitRelPath:${index + 1}: contains $matchedLiteral (use YokhanFormLabels)"
            }
        }

        check(encodingOffenders.isEmpty()) {
            "shared/ui/src/commonMain failed UTF-8/no-BOM/no-mojibake checks:\n" +
                encodingOffenders.joinToString("\n")
        }
        check(paletteOffenders.isEmpty()) {
            "YokhanFormKit.kt and YokhanRouteKit.kt must use colors.danger / colors.success instead of YokhanRed / YokhanGreen:\n" +
                paletteOffenders.joinToString("\n")
        }
        check(hardcodedFormLabelOffenders.isEmpty()) {
            "YokhanFormKit.kt must use YokhanFormLabels instead of hardcoded English UI strings:\n" +
                hardcodedFormLabelOffenders.joinToString("\n")
        }
    }
}

tasks.named("check") {
    dependsOn(checkSharedUiDesignGuards)
}

tasks.matching { it.name == "desktopTest" }.configureEach {
    dependsOn(checkSharedUiDesignGuards)
}
