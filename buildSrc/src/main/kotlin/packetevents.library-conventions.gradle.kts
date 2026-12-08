import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import groovy.util.Node
import java.io.ByteArrayOutputStream
import java.util.*

plugins {
    `java-library`
    `maven-publish`
}

group = rootProject.group
version = rootProject.version
description = rootProject.description

repositories {
    mavenCentral()
    maven("https://oss.sonatype.org/content/groups/public/")
}

val isShadow = project.pluginManager.hasPlugin("com.gradleup.shadow")

// configuration which is added to runtime classpath and published as a dependency
val apiAndPublish: Configuration by configurations.creating {
    configurations.api.get().extendsFrom(this)
}

val envProperties = Properties()
val envFile = File(".env")
if (envFile.exists()) envFile.reader(Charsets.UTF_8).use { reader ->
    envProperties.load(reader)
}

fun getEnvVar(name: String): String? {
    return System.getenv(name) ?: envProperties.getProperty(name)
}

fun getCurrentGitBranchName(): String {
    val result = project.providers.exec {
        commandLine("git", "rev-parse", "--abbrev-ref", "HEAD")
    }.standardOutput.asText.get()
    return result
}

fun getShortCommitHash(): String {
    val result = project.providers.exec {
        commandLine("git", "rev-parse", "--short", "HEAD")
    }.standardOutput.asText.get()
    return result
}

dependencies {
    compileOnly("org.jetbrains:annotations:23.0.0")
}

java {
    withSourcesJar()
    withJavadocJar()
    disableAutoTargetJvm()
}

tasks {
    withType<JavaCompile> {
        options.compilerArgs.add("-parameters")
        options.compilerArgs.add("-g")

        sequenceOf("unchecked", "deprecation", "removal")
            .forEach { options.compilerArgs.add("-Xlint:$it") }

        options.encoding = Charsets.UTF_8.name()
        // Set the release flag. This configures what version bytecode the compiler will emit, as well as what JDK APIs are usable.
        // See https://openjdk.java.net/jeps/247 for more information.
        options.release = 8
    }

    javadoc {
        title = "packetevents-${project.name} v${rootProject.version}"
        options.encoding = Charsets.UTF_8.name()
        options.overview = rootProject.file("buildSrc/src/main/resources/javadoc-overview.html").toString()
        destinationDir = file("${project.layout.buildDirectory.asFile.get()}/docs/javadoc")
        options {
            (this as CoreJavadocOptions).addBooleanOption("Xdoclint:none", true)
        }
    }

    processResources {
        // Capture project.version at configuration time. Reading project.version
        // inside the filesMatching closure invokes Task.project at execution time,
        // which org.gradle.configuration-cache=true forbids.
        val projectVersion = project.version
        inputs.property("version", projectVersion)
        filesMatching(listOf("plugin.yml", "bungee.yml", "velocity-plugin.json", "fabric.mod.json")) {
            expand("version" to projectVersion)
        }
    }

    jar {
        if (isShadow) {
            archiveClassifier = "default"
        } else {
            destinationDirectory = rootProject.layout.buildDirectory.dir("libs")
        }
    }

    sequenceOf("sourcesJar", "javadocJar").forEach {
        named<Jar>(it) {
            destinationDirectory = rootProject.layout.buildDirectory.dir("libs")
        }
    }

    val writeVersionFile = register("writeVersionFile") {
        description = "Creates the PE version file"
        val outFile = layout.buildDirectory.file("generated/${rootProject.name}_${project.name}_version.txt")
        outputs.file(outFile)

        val projectVersion = project.version.toString()

        doLast {
            outFile.map { it.asFile }.get().apply {
                parentFile.mkdirs()
                writeText(projectVersion)
            }
        }
    }

    // write version file to each jar; this solves our issue of modrinth not accepting
    // uploads of the same file twice, caused by the sources jar of some modules not changing for some versions
    withType<Jar> {
        dependsOn(writeVersionFile)
        metaInf {
            from(writeVersionFile)
        }
    }

    defaultTasks("build")
}

publishing {
    publications {
        create<MavenPublication>("shadow") {
            groupId = project.group as String
            artifactId = "packetevents-" + project.name
            version = rootProject.ext["artifactVersion"] as String

            if (isShadow) {
                artifact(project.tasks.withType<ShadowJar>().getByName("shadowJar").archiveFile)

                val allDependencies = project.provider {
                    project.configurations.getByName("shadow").allDependencies
                        .filter { it is ProjectDependency || it !is FileCollectionDependency }
                }

                pom {
                    withXml {
                        val (libraryDeps, projectDeps) = allDependencies.get().partition { it !is ProjectDependency }
                        val dependenciesNode =
                            asNode().get("dependencies") as? Node ?: asNode().appendNode("dependencies")

                        libraryDeps.forEach {
                            val dependencyNode = dependenciesNode.appendNode("dependency")
                            dependencyNode.appendNode("groupId", it.group)
                            dependencyNode.appendNode("artifactId", it.name)
                            dependencyNode.appendNode("version", it.version)
                            dependencyNode.appendNode("scope", "compile")
                        }

                        // project dependencies are other packetevents subprojects
                        // which this subproject depends on, so it's fine to assume some stuff here
                        projectDeps.forEach {
                            val dependencyNode = dependenciesNode.appendNode("dependency")
                            dependencyNode.appendNode("groupId", it.group)
                            dependencyNode.appendNode("artifactId", "packetevents-" + it.name)
                            dependencyNode.appendNode("version", rootProject.ext["artifactVersion"])
                            dependencyNode.appendNode("scope", "compile")
                        }
                    }
                }

                artifact(tasks["sourcesJar"])
            } else {
                from(components["java"])
            }

            pom {
                name = "${rootProject.name}-${project.name}"
                description = rootProject.description
                url = "https://github.com/retrooper/packetevents"

                licenses {
                    license {
                        name = "GPL-3.0"
                        url = "https://www.gnu.org/licenses/gpl-3.0.html"
                    }
                }

                developers {
                    developer {
                        id = "retrooper"
                        name = "Retrooper"
                        email = "retrooperdev@gmail.com"
                    }
                }

                scm {
                    connection = "scm:git:https://github.com/retrooper/packetevents.git"
                    developerConnection = "scm:git:https://github.com/retrooper/packetevents.git"
                    url = "https://github.com/retrooper/packetevents/tree/2.0"
                }
            }
        }
    }

    repositories {
        maven {
            val snapshotUrl = getEnvVar("MAVEN_SNAPSHOT_URL") ?: return@maven
            val releaseUrl = getEnvVar("MAVEN_RELEASE_URL") ?: return@maven

            // Check which URL should be used
            url = uri(if ((version as String).endsWith("SNAPSHOT")) snapshotUrl else releaseUrl)

            val mavenUsername = getEnvVar("MAVEN_USERNAME") ?: return@maven
            val mavenPassword = getEnvVar("MAVEN_PASSWORD") ?: return@maven

            credentials {
                username = mavenUsername
                password = mavenPassword
            }
        }
    }
}

// So that SNAPSHOT is always the latest SNAPSHOT
configurations.all {
    resolutionStrategy.cacheDynamicVersionsFor(0, TimeUnit.SECONDS)
}

val taskNames = gradle.startParameter.taskNames
if (taskNames.any { it.contains("build") }
    && taskNames.any { it.contains("publish") }) {
    throw IllegalStateException("Cannot build and publish at the same time.")
}
