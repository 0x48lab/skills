plugins {
    kotlin("jvm") version "2.5.0"
    id("com.gradleup.shadow") version "9.6.1"
    id("xyz.jpenilla.run-paper") version "3.1.0"
}

group = "com.hacklab.minecraft"
version = "0.5.1"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") {
        name = "papermc-repo"
    }
    maven("https://jitpack.io") {
        name = "jitpack"
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.277-stable")
    compileOnly("com.github.MilkBowl:VaultAPI:1.7.1")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8")

    // Database connection pool (pure Java, relocates cleanly).
    // slf4j is provided by Paper at runtime, so exclude it to avoid bundling a conflicting copy.
    implementation("com.zaxxer:HikariCP:5.1.0") {
        exclude(group = "org.slf4j")
    }
    // JDBC drivers bundled for MySQL / PostgreSQL.
    // SQLite driver (org.xerial:sqlite-jdbc) is already provided by Paper at runtime.
    implementation("com.mysql:mysql-connector-j:9.1.0")
    implementation("org.postgresql:postgresql:42.7.4")

    // Test
    testImplementation(kotlin("test"))
    // 26.3 互換テスト用（Material / EntityType / イベントクラスを実体で検証する）
    testImplementation("io.papermc.paper:paper-api:26.3.build.277-stable")
    testImplementation("com.github.MilkBowl:VaultAPI:1.7.1")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    // SQLite driver for tests (not present on the test classpath since Paper provides it at runtime)
    testImplementation("org.xerial:sqlite-jdbc:3.47.1.0")
    // slf4j-api for tests: HikariCP needs it at class-init. At runtime Paper provides it,
    // so it is excluded from the shaded jar; tests have no Paper, hence add it here.
    testImplementation("org.slf4j:slf4j-api:2.0.16")
}

tasks.test {
    useJUnitPlatform()
}

tasks {
    runServer {
        minecraftVersion("26.3")
        // Notoriety 連携も確認できるよう同時に読み込む（先に roleplaygame で ./gradlew build しておく）
        pluginJars(fileTree("../roleplaygame/build/libs") { include("notoriety-*-all.jar") })
    }
}

val targetJavaVersion = 25
kotlin {
    jvmToolchain(targetJavaVersion)
}

tasks.build {
    dependsOn("shadowJar")
}

tasks.shadowJar {
    archiveClassifier.set("all")

    // Relocate Kotlin to avoid conflicts with other plugins
    relocate("kotlin", "com.hacklab.minecraft.skills.kotlin")

    // Merge META-INF/services so all bundled JDBC drivers (java.sql.Driver) are registered.
    // Shadow 9 drops duplicate files by default, so service files must be let through to be merged.
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
}

tasks.processResources {
    val props = mapOf("version" to version)
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}
