
plugins {
    id("com.gtnewhorizons.gtnhconvention")
}

configurations.all {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.github.GTNewHorizons:lwjgl3ify"))
            .using(module("com.github.GTNewHorizons:lwjgl3ify:3.1.1"))
    }
}

// runtimeOnlyNonPublishable also reaches the test runtime, which must stay on the compile minimums
configurations.matching { it.name == "testRuntimeClasspath" }.configureEach {
    resolutionStrategy.force("com.github.GTNewHorizons:Angelica:2.1.61", "com.github.GTNewHorizons:GTNHLib:0.11.41")
}

val forwardedRunProperties = System.getProperties().stringPropertyNames().filter {
    it.startsWith("angelica.") || it.startsWith("quickPlay") || it.startsWith("fml.queryResult")
}

minecraft {
    // Must equal the LWJGL release lwjgl3ify 3.1.1 ships.
    lwjgl3Version = "3.4.3"
    lwjgl3Bindings.addAll("shaderc", "spvc")
}

tasks.withType<JavaExec>().matching { it.name.startsWith("runClient") }.configureEach {
    for (name in forwardedRunProperties) {
        jvmArgs("-D$name=${System.getProperty(name)}")
    }
}

tasks.test {
    useJUnitPlatform()
}
