plugins {
    application
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    runtimeOnly("org.xerial:sqlite-jdbc:3.46.1.0")
}

application {
    mainClass.set("aircraftwar.server.Lab5Server")
}