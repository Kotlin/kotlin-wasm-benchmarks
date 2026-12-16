@file:OptIn(
    ExperimentalWasmDsl::class,
    KotlinxBenchmarkPluginExperimentalApi::class
)

import de.undercouch.gradle.tasks.download.Download
import kotlinx.benchmark.gradle.*
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinJsCompile
import org.jetbrains.kotlin.gradle.dsl.toolchain.wasiadapter.WasiAdapterFlavor
import org.jetbrains.kotlin.gradle.targets.js.dsl.KotlinJsBinaryMode
import org.jetbrains.kotlin.gradle.targets.js.ir.*
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsExec
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.js.npm.tasks.KotlinNpmInstallTask
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnLockMismatchReport
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.component.WasmComponentizeTask
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.d8.D8EnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.d8.D8Plugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimeEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimeExec
import org.jetbrains.kotlin.gradle.targets.wasm.wasmtime.WasmtimePlugin

buildscript {
    repositories {
        gradlePluginPortal()
        maven(uri("./kotlin-compiler"))
//        mavenLocal()
    }

    val kotlin_version: String by project

    dependencies {
//        classpath("org.jetbrains.kotlinx:kotlinx-benchmark-plugin:0.4.17")
//        classpath("org.jetbrains.kotlinx:kotlinx-benchmark-plugin:0.5.0-SNAPSHOT")
        classpath(files("./kotlinx-benchmarks/kotlinx-benchmark-plugin-0.7.0.jar"))
        classpath("com.squareup:kotlinpoet:1.3.0")
        classpath("org.jetbrains.kotlin:kotlin-compiler-embeddable:$kotlin_version")
    }
}

plugins {
    kotlin("multiplatform")
    id("de.undercouch.download") version "5.5.0"
}

apply {
    plugin<BenchmarksPlugin>()
}

// applied by KGP
plugins.withType<NodeJsPlugin> {
    the<NodeJsEnvSpec>().version.set(libs.versions.nodejs)
}
plugins.withType<WasmNodeJsPlugin> {
    the<WasmNodeJsEnvSpec>().version.set(libs.versions.nodejs)
}
plugins.withType<BinaryenPlugin> {
    the<BinaryenEnvSpec>().version.set(libs.versions.binaryen)
}
plugins.withType<WasmtimePlugin> {
    the<WasmtimeEnvSpec>().version.set(libs.versions.wasmtime)
}

apply<D8Plugin>()
the<D8EnvSpec>().version.set(libs.versions.v8)

allprojects.forEach {
    it.tasks.withType<KotlinNpmInstallTask>().configureEach {
        args.add("--ignore-engines")
    }
}

repositories {
    mavenCentral()
    maven(uri("./kotlin-compiler"))
    maven(uri("https://maven.pkg.jetbrains.space/kotlin/p/kotlin/bootstrap/"))
    mavenLocal()
}

kotlin {
    js {
        this as KotlinJsIrTarget
        //d8()
        nodejs()
    }

    wasmJs {
        nodejs()
    }

    wasmWasi {
        wasmtime()
        @Suppress("DEPRECATION")
        nodejs()
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(kotlin("stdlib-common"))
                implementation(files("./kotlinx-benchmarks/kotlinx-benchmark-runtime-0.7.0.jar"))
                implementation(libs.kotlinx.coroutines.core)
            }
        }

        val wasmJsMain by getting {
            dependencies {
                implementation(files("./kotlinx-benchmarks/kotlinx-benchmark-runtime-wasm-js-0.7.0.klib"))
            }
        }

        val wasmWasiMain by getting {
            dependencies {
                implementation(files("./kotlinx-benchmarks/kotlinx-benchmark-runtime-wasm-wasi-0.7.0.klib"))
            }
        }

        val jsMain by getting {
            dependencies {
                implementation(files("./kotlinx-benchmarks/kotlinx-benchmark-runtime-js-0.7.0.klib"))
            }
        }
    }
}

val customEngines: DomainObjectCollection<CustomEngine> = objects.domainObjectContainer(CustomEngine::class.java)

fun addCustomEngine(
    targetName: String,
    getFile: (JsIrBinary) -> Provider<RegularFile>,
    engineName: String,
    enginePath: Provider<RegularFile>,
    engineArguments: (RegularFile) -> List<String>,
) {
    val isJs = targetName == "js"
    kotlin.targets.getByName(targetName)
        .compilations
        .matching { it.compilationName.endsWith("Benchmark") }
        .all {
            this as KotlinJsIrCompilation

            binaries
                .all {
                    val isProd = this.mode == KotlinJsBinaryMode.PRODUCTION

                    customEngines.add(
                        CustomEngine(
                            name = targetModeAndEngine(
                                engineName,
                                isJs = isJs,
                                isProd = isProd
                            ),
                            enginePath = enginePath,
                            engineArguments = getFile(this).map {
                                engineArguments(it)
                            },
                        )
                    )
                }
        }
}

fun addJsCustomEngine(
    engineName: String,
    enginePath: Provider<RegularFile>,
    engineArguments: (RegularFile) -> List<String>,
) {
    addCustomEngine(
        "js",
        JsIrBinary::mainFile,
        engineName,
        enginePath,
        engineArguments,
    )
}

fun addWasmJsCustomEngine(
    engineName: String,
    enginePath: Provider<RegularFile>,
    engineArguments: (RegularFile) -> List<String>,
) {
    addCustomEngine(
        "wasmJs",
        { binary ->
            if (binary.mode == KotlinJsBinaryMode.PRODUCTION) {
                (binary as ExecutableWasm).mainOptimizedFile
            } else {
                binary.mainFile
            }
        },
        engineName,
        enginePath,
        engineArguments,
    )
}

fun addJsRuntimeCustomEngine(
    engineName: String,
    enginePath: Provider<RegularFile>,
    jsEngineArguments: (RegularFile) -> List<String>,
    wasmJsEngineArguments: (RegularFile) -> List<String>,
) {
    addJsCustomEngine(
        engineName,
        enginePath,
        jsEngineArguments,
    )

    addWasmJsCustomEngine(
        engineName,
        enginePath,
        wasmJsEngineArguments,
    )
}

fun addWasmWasiCustomEngine(
    engineName: String,
    enginePath: Provider<RegularFile>,
    engineArguments: (RegularFile) -> List<String>,
) {
    addCustomEngine(
        "wasmWasi",
        {
            (it as ExecutableWasm).mainWasmFile
        },
        engineName,
        enginePath,
        engineArguments,
    )
}

fun targetModeAndEngine(
    engine: String,
    isJs: Boolean,
    isProd: Boolean
): String {
    val target = if (isJs) "Js" else "Wasm"
    val mode = if (isProd) "Prod" else "Dev"
    return "${target}_${mode}_$engine"
}

val jsStubsFile = layout.projectDirectory.file("jsStubs.js").asFile.absolutePath

val toolsDirectory = layout.buildDirectory.dir("tools")

///////////////////////////////// JS SHELL /////////////////////////////////////////////////////////
val jsShellVersion = libs.versions.jsShell.get()
val jsShellSuffix = when (currentOsType) {
    OsType(OsName.LINUX, OsArch.X86_32) -> "linux-i686"
    OsType(OsName.LINUX, OsArch.X86_64) -> "linux-x86_64"
    OsType(OsName.MAC, OsArch.X86_64),
    OsType(OsName.MAC, OsArch.ARM64) -> "mac"

    OsType(OsName.WINDOWS, OsArch.X86_32) -> "win32"
    OsType(OsName.WINDOWS, OsArch.X86_64) -> "win64"
    else -> error("unsupported os type $currentOsType")
}

fun getDirectoryForStrings(vararg names: String): String = names.joinToString("_") { it.replace(".", "_") }

val jsShellDownloadDirectory = "https://archive.mozilla.org/pub/firefox/releases/$jsShellVersion/jsshell"
val jsShellFileName = "jsshell-$jsShellSuffix.zip"
val jsShellDirectory =
    toolsDirectory.map { it.dir(getDirectoryForStrings("JsShell", jsShellSuffix, jsShellVersion)).asFile }
val jsShellUnpackedDirectory = jsShellDirectory.map { it.resolve(jsShellFileName) }
val jsShellDownload = tasks.register("jsShellDownload", Download::class) {
    src("$jsShellDownloadDirectory/$jsShellFileName")
    dest(jsShellUnpackedDirectory)
    overwrite(false)
}

val unzipJsShell = tasks.register("unzipJsShell", Copy::class) {
    dependsOn(jsShellDownload)
    from(zipTree(jsShellDownload.map { it.dest }))
    into(jsShellDownload.map { it.dest.resolveSibling("unpacked") })
}

addJsRuntimeCustomEngine(
    "JsShell",
    layout.file(unzipJsShell.map { it.destinationDir.resolve("js") }),
    { listOf("-f", jsStubsFile, it.asFile.absolutePath, "<ARGUMENTS>") },
    { listOf("--module", it.asFile.absolutePath, "--", "<ARGUMENTS>") },
)

///////////////////////////////// JSC /////////////////////////////////////////////////////////
val jscOsDependentClassifier = when (currentOsType.name) {
    OsName.MAC -> "tahoe"
    OsName.LINUX -> "linux64"
    OsName.WINDOWS -> "win64"
    else -> error("unsupported os type $currentOsType")
}

val jscOsDependentRevision = when (currentOsType.name) {
    OsName.MAC -> libs.versions.jscTahoe
    OsName.LINUX -> libs.versions.jscLinux
    OsName.WINDOWS -> libs.versions.jscWindows
    else -> error("unsupported os type $currentOsType")
}.get()

val jscDownloadDirectory = "https://packages.jetbrains.team/files/p/kt/kotlin-file-dependencies/javascriptcore"
val jscFileName = "${jscOsDependentClassifier}_$jscOsDependentRevision.zip"
val jscDirectory = toolsDirectory.map {
    it.dir(
        getDirectoryForStrings(
            "jsc",
            jscOsDependentClassifier,
            jscOsDependentRevision
        )
    ).asFile
}
val jscUnpackedDirectory = jscDirectory.map { it.resolve(jscFileName) }
val jscDownload = tasks.register("jscDownload", Download::class) {
    src("$jscDownloadDirectory/$jscFileName")
    dest(jscUnpackedDirectory)
    overwrite(false)
}

val unzipJsc = tasks.register("unzipJsc", UnzipJsc::class) {
    from.setFrom(jscDownload.map { it.dest })

    into.fileProvider(jscDownload.map { it.dest.resolveSibling("unpacked") })

    val isLinux = currentOsType.name == OsName.LINUX
    getIsLinux.set(isLinux)
}

val createJscRunner = tasks.register("createJscRunner", CreateJscRunner::class) {
    osTypeName.set(currentOsType.name)

    val runnerFileName = if (currentOsType.name == OsName.WINDOWS) "runJsc.cmd" else "runJsc"
    val runnerFilePath = jscDirectory.map { it.resolve(runnerFileName) }
    outputFile.fileProvider(runnerFilePath)

    inputDirectory.set(unzipJsc.flatMap { it.into })
}

addJsRuntimeCustomEngine(
    "Jsc",
    createJscRunner.flatMap { it.outputFile },
    { listOf(jsStubsFile, it.asFile.absolutePath, "--", "<ARGUMENTS>") },
    { listOf(jsStubsFile, it.asFile.absolutePath, "--", "<ARGUMENTS>") },
)

///////////////////////////////// WASM TIME /////////////////////////////////////////////////////////
val wasmtimeVersion = libs.versions.wasmtime.get()
val wasmtimePlatformSuffix = when (currentOsType) {
    OsType(OsName.LINUX, OsArch.X86_64) -> "x86_64-linux"
    OsType(OsName.MAC, OsArch.X86_64) -> "x86_64-macos"
    OsType(OsName.MAC, OsArch.ARM64) -> "aarch64-macos"
    OsType(OsName.WINDOWS, OsArch.X86_32),
    OsType(OsName.WINDOWS, OsArch.X86_64) -> "x86_64-windows"

    else -> error("unsupported os type $currentOsType")
}
val wasmtimeSuffix = when (currentOsType.name) {
    OsName.LINUX -> "tar.xz"
    OsName.MAC -> "tar.xz"
    OsName.WINDOWS -> "zip"
    else -> error("unsupported os type $currentOsType")
}

val wasmTimeDownloadDirectory = "https://github.com/bytecodealliance/wasmtime/releases/download/v$wasmtimeVersion"
val wasmTimeFileName = "wasmtime-v$wasmtimeVersion-$wasmtimePlatformSuffix.$wasmtimeSuffix"
val wasmTimeDirectory =
    toolsDirectory.map { it.dir(getDirectoryForStrings("WasmTime", wasmtimeVersion, wasmtimePlatformSuffix)).asFile }
val wasmTimeUnpackedDirectory = wasmTimeDirectory.map { it.resolve(wasmTimeFileName) }
val wasmTimeDownload = tasks.register("wasmTimeDownload", Download::class) {
    src("$wasmTimeDownloadDirectory/$wasmTimeFileName")
    dest(wasmTimeUnpackedDirectory)
    overwrite(false)
}

val unzipWasmtime = tasks.register("unzipWasmtime", UnzipWasmtime::class) {
    from.setFrom(wasmTimeDownload.map { it.dest })

    val currentOsTypeForConfigurationCache = currentOsType.name

    getIsWindows.set(currentOsTypeForConfigurationCache !in setOf(OsName.MAC, OsName.LINUX))

    into.set(project.layout.dir(wasmTimeDownload.map { it.dest.resolveSibling("unpacked") }))
}

addWasmWasiCustomEngine(
    "Wasmtime",
    unzipWasmtime.flatMap {
        it.into.dir("wasmtime-v$wasmtimeVersion-$wasmtimePlatformSuffix").map { dir -> dir.file("wasmtime") }
    },
    {
        listOf(
            "--dir=/",
            it.asFile.absolutePath,
            "STUB",
            "<ARGUMENTS>"
        )
    }
)

///////////////////////////////// V8 /////////////////////////////////////////////////////////

addJsRuntimeCustomEngine(
    "D8",
    layout.file(the(D8EnvSpec::class).executable.map { File(it) }),
    { listOf(jsStubsFile, it.asFile.absolutePath, "--", "<ARGUMENTS>") },
    { listOf("--module", it.asFile.absolutePath, "--", "<ARGUMENTS>") },
)

val SINGLE_ITERATION = 1
val BENCHMARK_ITERATIONS = 5
val WARMUP_ITERATIONS = 10
val VOLATILE_WARMUP_ITERATIONS = 30
val ITERATION_TIME = 50L
val MICRO_ITERATION_TIME = 200L
val SINGLE_SHOT_TIME = 1L
val MILLIS = "millis"
val NANOS = "nanos"

benchmark {
    configurations {
        customEngines.all(
            Action<CustomEngine> {
                val engine = this
                with(create("fastMacro_${engine.name}")) {
                    iterations = BENCHMARK_ITERATIONS
                    warmups = WARMUP_ITERATIONS
                    iterationTime = ITERATION_TIME
                    iterationTimeUnit = MILLIS
                    outputTimeUnit = MILLIS
                    reportFormat = "json"
                    mode = "avgt"
                    advanced("jsUseBridge", true)
                    includes.add("macroBenchmarks.MacroBenchmarksFast")
                    advanced("wasmFork", "perBenchmark")
                    customEngine = engine
                }
                with(create("slowMacro_${engine.name}")) {
                    iterations = SINGLE_ITERATION
                    warmups = WARMUP_ITERATIONS
                    iterationTime = SINGLE_SHOT_TIME
                    iterationTimeUnit = NANOS
                    outputTimeUnit = MILLIS
                    reportFormat = "json"
                    mode = "avgt"
                    advanced("jsUseBridge", true)
                    includes.add("macroBenchmarks.MacroBenchmarksSlow")
                    includes.add("macroBenchmarks.coroutinesSlowBenchmarks")
                    advanced("wasmFork", "perBenchmark")
                    customEngine = engine
                }
                /*
                 * Per engine, split `microBenchmarks` into three non-overlapping sets:
                 *   - volatileMicro: this VM's list in `VolatileMicroBenchmarksByVm`
                 *   - slowMicro: `SlowMicroBenchmarks` minus whatever volatileMicro already claimed
                 *   - fastMicro: everything else
                 *
                 * If the VM has no entry, volatileMicro still exists as a no-op (TeamCity always invokes it).
                 *
                 * Deriving `slowOnly` must account for `BenchmarkNamePattern`'s substring matching,
                 * or a benchmark could run under both `slowMicro` and `volatileMicro` —
                 * the publisher expects each benchmark reported exactly once.
                 */
                val engineVm = engine.name.substringAfterLast("_")
                val volatileMicroBenchmarks = VolatileMicroBenchmarksByVm[engineVm]
                val slowOnlyMicroBenchmarks = SlowMicroBenchmarks.filterNot { slowName ->
                    (volatileMicroBenchmarks ?: emptyList()).any { volatilePattern -> volatilePattern in slowName }
                }
                with(create("fastMicro_${engine.name}")) {
                    iterations = BENCHMARK_ITERATIONS
                    warmups = WARMUP_ITERATIONS
                    iterationTime = MICRO_ITERATION_TIME
                    iterationTimeUnit = MILLIS
                    outputTimeUnit = MILLIS
                    reportFormat = "json"
                    mode = "avgt"
                    advanced("jsUseBridge", true)
                    includes.add("microBenchmarks")
                    excludes.addAll(slowOnlyMicroBenchmarks)
                    excludes.addAll(volatileMicroBenchmarks ?: emptyList())
                    advanced("wasmFork", "perBenchmark")
                    customEngine = engine
                }
                with(create("slowMicro_${engine.name}")) {
                    iterations = BENCHMARK_ITERATIONS
                    warmups = WARMUP_ITERATIONS
                    iterationTime = MICRO_ITERATION_TIME
                    iterationTimeUnit = MILLIS
                    outputTimeUnit = MILLIS
                    reportFormat = "json"
                    mode = "avgt"
                    advanced("jsUseBridge", true)
                    includes.addAll(slowOnlyMicroBenchmarks)
                    advanced("wasmFork", "perBenchmark")
                    customEngine = engine
                }
                with(create("volatileMicro_${engine.name}")) {
                    iterations = BENCHMARK_ITERATIONS
                    warmups = VOLATILE_WARMUP_ITERATIONS
                    iterationTime = MICRO_ITERATION_TIME
                    iterationTimeUnit = MILLIS
                    outputTimeUnit = MILLIS
                    reportFormat = "json"
                    mode = "avgt"
                    advanced("jsUseBridge", true)
                    if (volatileMicroBenchmarks != null) {
                        includes.addAll(volatileMicroBenchmarks)
                    } else {
                        excludes.add(".*")
                    }
                    advanced("wasmFork", "perBenchmark")
                    customEngine = engine
                }
            }
        )
    }
    targets {
        register("js") {
            this as JsBenchmarkTarget
            this.jsBenchmarksExecutor = JsBenchmarksExecutor.BuiltIn
        }
        register("wasmWasi")
        register("wasmJs")
    }
}

val customEngineProvisioningTasks = mapOf(
    "JsShell" to unzipJsShell,
    "Jsc" to createJscRunner,
    "Wasmtime" to unzipWasmtime,
)

// NodeJsExec launches custom engines; WasmtimeExec is the built-in wasmWasi runner, which ignores
// the custom engine but still resolves its path and arguments when writing the config file.
tasks.matching { it is NodeJsExec || it is WasmtimeExec }.configureEach {
    assert(name.endsWith("Benchmark"))
    customEngineProvisioningTasks.forEach { (marker, provisioningTask) ->
        if (name.contains(marker)) dependsOn(provisioningTask)
    }

    // The plugin reads the custom engine's arguments only in doFirst, so the tasks producing
    // the benchmarked binary (e.g. wasmWasi componentize) are not picked up automatically.
    val taskName = name
    project.the<BenchmarksExtension>().configurations
        .firstOrNull { taskName.endsWith("${it.name.replaceFirstChar(Char::uppercase)}Benchmark") }
        ?.customEngine
        ?.engineArguments
        ?.let { inputs.property("customEngineArguments", it) }
}

// KGP gives non-main compilations the REACTOR adapter, which has no `wasi:cli/run` export,
// but benchmark binaries are executed as commands.
// In afterEvaluate so that it runs after KGP has set the default request on the task.
afterEvaluate {
    tasks.withType<WasmComponentizeTask>().configureEach {
        if (name.contains("Benchmark")) {
            wasiAdapterRequest.get().flavor.set(WasiAdapterFlavor.COMMAND)
        }
    }
}

tasks.withType<KotlinJsCompile> {
    compilerOptions.freeCompilerArgs.add("-Xskip-prerelease-check")
}

rootProject.the<YarnRootExtension>().yarnLockMismatchReportProperty =
    YarnLockMismatchReport.NONE