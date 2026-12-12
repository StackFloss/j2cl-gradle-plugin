pluginManagement {
    repositories {
        gradlePluginPortal()
        // com.vanniktech.maven.publish is published to Maven Central, not the Plugin Portal.
        mavenCentral()
    }
}

rootProject.name = "j2cl-gradle-plugin"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}
