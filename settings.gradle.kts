rootProject.name = "drugcalc"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
    versionCatalogs {
        create("ktorLibs") {
            from("io.ktor:ktor-version-catalog:3.6.1")
        }
    }
}

include(":sharedLogic")
include(":sharedTestLogic")
include(":sharedTypes")
include(":db")
include(":dbTestLogic")
include(":calc")
include(":calcTestLogic")
include(":server")
include(":cmdClient")
