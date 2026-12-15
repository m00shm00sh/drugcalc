plugins {
    id("kotlin-jvm-conventions")
    application
    alias(libs.plugins.kotlin.plugin.dataframe)
    alias(ktorLibs.plugins.ktor)
    alias(libs.plugins.kotlin.plugin.serialization)
}

group = "com.moshy.drugcalc.cmdclient"
version = "0.0.1"

application {
    mainClass = "com.moshy.drugcalc.cmdclient.ApplicationKt"
}

dependencies {
    implementation(project(":sharedLogic"))
    implementation(project(":sharedTypes"))

    implementation(kotlin("reflect"))
    implementation(libs.kx.dataframe)
    implementation(libs.plotly.kt)
//  do not directly include kx-html; it will conflict with PlotlyKt's kx-html version and throw a MethodNotFound
//    implementation(libs.kx.html)
    implementation(libs.logback.classic)
    implementation(ktorLibs.client.core)
    implementation(ktorLibs.client.java)
    implementation(ktorLibs.client.contentNegotiation)
    implementation(ktorLibs.serialization.kotlinx.json)
    implementation(libs.krepl)

    testImplementation(libs.kx.coroutines.test)
    testImplementation(ktorLibs.client.mock)
    testImplementation(project(":sharedTestLogic"))
}

tasks.shadowJar {
    mergeServiceFiles()
}