
// Compile the same Java JMH fixtures for each loader implementation.
dependencies {
    implementation("org.openjdk.jmh:jmh-core:1.37")
    annotationProcessor("org.openjdk.jmh:jmh-generator-annprocess:1.37")
    implementation("org.robolectric:sandbox:4.16.1")
}

// Exit the build JVM before starting measurement JVMs.
tasks.register("configurationValidationClasspath") {
    dependsOn(tasks.classes)
    doLast {
        file(providers.gradleProperty("configurationValidationClasspathOutput").get())
            .writeText(sourceSets.main.get().runtimeClasspath.asPath)
    }
}
