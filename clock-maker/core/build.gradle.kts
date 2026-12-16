plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation("org.smali:dexlib2:2.5.2")
    implementation("com.android.tools.build:apksig:8.5.2")
    testImplementation(kotlin("test"))
    testImplementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
}
application { mainClass.set("clockmaker.CliKt") }
tasks.test { useJUnit() }
