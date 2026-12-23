plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.kotlin.compose) apply false
}
if (System.getenv("GITHUB_ACTIONS") == "true") {
  gradle.buildFinished {
    val failure = failure
    if (failure != null) {
      val chain = generateSequence(failure as Throwable?) { it.cause }.take(6)
        .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
      println("::error title=Gradle build failed::" + chain.replace("%","%25").replace("\n","%0A").take(4000))
    }
  }
}
