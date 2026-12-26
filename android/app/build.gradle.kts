import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 仓库网页是唯一的内置题源。生成物只进 build 目录，禁止从便携副本中打包个人数据。
val sourcePage = rootProject.layout.projectDirectory.file("../AI玩具对话题库.html")
val generatedBank = layout.buildDirectory.dir("generated/assets/questionBank")
val generateQuestionBank by tasks.registering {
    inputs.file(sourcePage).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(generatedBank.map { it.file("bank.json") })
    doLast {
        val page = sourcePage.asFile.readText(Charsets.UTF_8)
        val matches = Regex("""<script id="seed" type="application/json">([\s\S]*?)</script>""")
            .findAll(page).toList()
        check(matches.size == 1) { "Expected exactly one HTML seed" }
        val raw = matches.single().groupValues[1]
        val seed = JsonSlurper().parseText(raw) as Map<*, *>
        val data = seed["data"] as Map<*, *>
        val questions = data["q"] as List<*>
        val categories = seed["categories"] as Map<*, *>
        check("saved" !in seed && data["r"] == emptyList<Any>() && data["env"] == emptyMap<String, Any>()) {
            "Only the original page without private test data may be packaged"
        }
        check(data["version"] == 1 && data["library"] == 3 && questions.isNotEmpty()) {
            "Unsupported or empty question bank"
        }
        val ids = mutableSetOf<String>()
        val codes = mutableSetOf<String>()
        questions.forEachIndexed { index, value ->
            val q = value as Map<*, *>
            val key = q["uid"] as String
            val code = q["id"] as String
            val language = q["lang"]
            val region = q["region"]
            check(key.matches(Regex("[a-zA-Z0-9_-]{1,90}")) && ids.add(key) &&
                code.matches(Regex("[A-Z][A-Z0-9_-]{0,23}")) && codes.add("$language-$code") &&
                q["cat"] in categories && q["quick"] is Boolean && (q["tags"] as List<*>).all { it is String } &&
                ((language == "zh" && region == "CN") || (language == "en" && region in listOf("US","UK","AU"))) &&
                q["setup"] is String && listOf("title","prompt","expected").all { !(q[it] as? String).isNullOrBlank() }
            ) { "Invalid or duplicate question at index $index ($key)" }
            if ("cn" in q) {
                val cn = q["cn"] as Map<*, *>
                val prompt = cn["prompt"] as? String
                check(cn.values.all { it is String } && (prompt.isNullOrEmpty() ||
                    prompt.lines().count(String::isNotBlank) == (q["prompt"] as String).lines().count(String::isNotBlank))
                ) { "Invalid Chinese translation for $key" }
            }
        }
        val output = generatedBank.get().file("bank.json").asFile
        output.parentFile.mkdirs()
        output.writeText(raw, Charsets.UTF_8)
        logger.lifecycle("Question bank packaged: ${questions.size} questions")
    }
}

// 每轮按实际文稿、语言、音色定位缓存。生成失败时中止打包，不允许错配旧录音。
val speechAssets = layout.buildDirectory.dir("generated/assets/speech")
val voiceRoot = rootProject.layout.projectDirectory.dir("voice")
val generateSpeech by tasks.registering(Exec::class) {
    dependsOn(generateQuestionBank)
    inputs.file(generatedBank.map { it.file("bank.json") })
    inputs.file(voiceRoot.file("build_voice.py"))
    inputs.dir(voiceRoot.dir("scripts"))
    inputs.files(voiceRoot.dir("packs").asFileTree.matching { include("*.zip") })
    outputs.dir(speechAssets)
    environment("PYTHONUTF8", "1")
    commandLine(
        providers.gradleProperty("voicePython").orElse("python").get(),
        voiceRoot.file("build_voice.py").asFile.absolutePath,
        "--bank", generatedBank.get().file("bank.json").asFile.absolutePath,
        "--out", speechAssets.get().dir("voice").asFile.absolutePath,
    )
}

android {
    namespace = "com.xdt.toytests"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.xdt.toytests"
        minSdk = 26
        targetSdk = 37
        versionCode = 3
        versionName = "1.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].assets.directories.add(generatedBank.get().asFile.absolutePath)
    sourceSets["main"].assets.directories.add(speechAssets.get().asFile.absolutePath)
}

tasks.named("preBuild") { dependsOn(generateSpeech) }

tasks.withType<Test>().configureEach {
    dependsOn(generateQuestionBank)
    inputs.file(generatedBank.map { it.file("bank.json") })
    systemProperty("toy.bank", generatedBank.get().file("bank.json").asFile.absolutePath)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.media3:media3-common:1.11.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("com.google.code.gson:gson:2.11.0") { isTransitive = false }
    annotationProcessor("androidx.room:room-compiler:2.8.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
}
