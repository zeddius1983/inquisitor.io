plugins {
    id("inquisitor.spring-conventions")
}

dependencies {
    api(libs.jspecify)
    api("org.springframework.ai:spring-ai-client-chat")
    api("tools.jackson.core:jackson-databind")

    compileOnly(libs.lombok)
    annotationProcessor(libs.lombok)

    testCompileOnly(libs.lombok)
    testAnnotationProcessor(libs.lombok)
    testImplementation("org.assertj:assertj-core")
}
