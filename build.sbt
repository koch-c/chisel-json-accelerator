scalacOptions ++= Seq(
  "-deprecation",
  "-feature",
  "-unchecked",
  // "-Xfatal-warnings",
  "-language:reflectiveCalls"
)

scalaVersion := "2.13.16"
val chiselVersion = "6.7.0"
addCompilerPlugin(
  "org.chipsalliance" % "chisel-plugin" % chiselVersion cross CrossVersion.full
)
libraryDependencies += "org.chipsalliance" %% "chisel" % chiselVersion
libraryDependencies += "edu.berkeley.cs" %% "chiseltest" % "6.0.0"
libraryDependencies += "com.fasterxml.jackson.core" % "jackson-core" % "2.20.1" % Test

// Registers the host-side client library in client/ as an sbt subproject.
lazy val client = project
  .in(file("client"))
  .settings(
    libraryDependencies += "com.fazecast" % "jSerialComm" % "2.11.4"
  )
  .dependsOn(LocalRootProject)

Test / unmanagedSources += (LocalRootProject / baseDirectory).value / "fpga" / "FpgaTestCases.scala"
