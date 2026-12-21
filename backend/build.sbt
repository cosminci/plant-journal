ThisBuild / scalaVersion := "3.10.1"
ThisBuild / organization := "com.cosminci.gardening"
ThisBuild / version      := "0.1.0"

val tapirV         = "1.14.2"
val apispecV       = "0.12.1"
val ironV          = "3.3.2"
val munitV         = "1.3.7"
val magnumV        = "2.0.0"
val sqliteV        = "3.55.0.0"
val flywayV        = "13.7.0"
val archUnitV      = "1.5.1"
val catsV          = "2.13.0"
val circeV         = "0.14.16"
val monocleV       = "3.3.0"
val slf4jV         = "2.0.20"
val oxV            = "1.1.3"
val scodecV        = "1.2.5"
val prometheusV    = "1.10.0"
val squantsV       = "1.8.3"
val pureconfigV    = "0.17.10"
val thumbnailatorV = "0.4.21"

Global / excludeLintKeys ++= Set(
  Debian / executableScriptName,
  Debian / sourceDirectory,
  Rpm / daemonStdoutLogFile,
  Rpm / executableScriptName,
  Rpm / name,
  Rpm / sourceDirectory,
  Universal / executableScriptName,
  UniversalDocs / name,
  UniversalSrc / name,
  rpmScriptsDirectory
)

// Match the packaged runtime's JVM flags (see image.ts): SQLite JDBC loads a native library, and
// Scala 3's LazyVals runtime still uses sun.misc.Unsafe. Without these, every JVM launched outside
// the packaged image (sbt's forked `run`, the forked test JVM) prints the JDK 24+ "restricted
// method" / "terminally deprecated" warnings on every startup.
val nativeAccessJavaOptions = Seq(
  "--enable-native-access=ALL-UNNAMED",
  "--sun-misc-unsafe-memory-access=allow"
)

lazy val root = (project in file("."))
  .enablePlugins(JavaAppPackaging)
  .settings(
    name                := "gardening-backend",
    Compile / mainClass := Some("gardening.app.Main"),
    // This app is never published as a library, so no one consumes its Scaladoc. `stage` (run for
    // the packaged image) otherwise triggers it regardless, and Scala 3's doc compiler front-end
    // silently drops the semanticdb/wartremover/-Werror flags it doesn't support, spamming
    // "Skipping unused scalacOptions" and "currently not supported" noise into every publish build.
    Compile / doc / sources                := Seq.empty,
    Compile / packageDoc / publishArtifact := false,
    scalacOptions ++= Seq(
      "-encoding",
      "utf8",
      "-feature",
      "-deprecation",
      "-unchecked",
      "-Werror",
      "-Wunused:all",
      "-Wvalue-discard",
      "-java-output-version",
      sys.props("java.specification.version")
    ),
    semanticdbEnabled      := true,
    semanticdbVersion      := scalafixSemanticdb.revision,
    semanticdbIncludeInJar := true,
    wartremoverErrors ++= Seq(
      Wart.Null,
      Wart.Return,
      Wart.Var,
      Wart.AsInstanceOf,
      Wart.IsInstanceOf,
      Wart.OptionPartial,
      Wart.TryPartial,
      Wart.EitherProjectionPartial,
      Wart.IterableOps,
      Wart.SeqApply,
      Wart.Equals,
      Wart.ToString
    ),
    Compile / compile / wartremoverErrors += Wart.DefaultArguments,
    coverageFailOnMinimum      := true,
    coverageExcludedPackages   := "gardening\\.adapters\\.prometheus\\..*",
    coverageMinimumStmtTotal   := 100,
    coverageMinimumBranchTotal := 100,
    coverageDataDir            := (Compile / classDirectory).value,
    // Keep diagnostic data in sbt's cached class output, not the application JAR.
    Compile / packageBin / mappings ~=
      (_.filterNot { case (_, path) =>
        path.startsWith("META-INF/semanticdb/") ||
        path.startsWith("scoverage-data/") ||
        path.startsWith("coverage-report/") ||
        path.startsWith("scoverage-report/")
      }),
    Test / fork := true,
    Test / javaOptions ++= nativeAccessJavaOptions,
    Compile / run / javaOptions ++= nativeAccessJavaOptions,
    // tapir pulls Netty's `netty-all` aggregate, which drags in codecs this app never uses (and
    // whose jdeps analysis breaks jlink on a missing optional aalto module). Dropping them fixes
    // the jlink build and trims the runtime jars.
    excludeDependencies ++= Seq(
      "io.netty" % "netty-codec-xml",
      "io.netty" % "netty-codec-mqtt",
      "io.netty" % "netty-codec-redis",
      "io.netty" % "netty-codec-smtp",
      "io.netty" % "netty-codec-stomp",
      "io.netty" % "netty-codec-memcache",
      "io.netty" % "netty-codec-haproxy",
      "io.netty" % "netty-codec-protobuf",
      "io.netty" % "netty-codec-marshalling",
      "io.netty" % "netty-transport-rxtx",
      "io.netty" % "netty-transport-sctp",
      "io.netty" % "netty-transport-udt",
      "io.netty" % "netty-handler-ssl-ocsp"
    ),
    libraryDependencies ++= Seq(
      "com.softwaremill.sttp.tapir"   %% "tapir-core"                             % tapirV,
      "com.softwaremill.sttp.tapir"   %% "tapir-netty-server-sync"                % tapirV,
      "com.softwaremill.sttp.tapir"   %% "tapir-json-circe"                       % tapirV,
      "com.softwaremill.sttp.tapir"   %% "tapir-openapi-docs"                     % tapirV,
      "com.softwaremill.sttp.tapir"   %% "tapir-files"                            % tapirV,
      "com.softwaremill.sttp.tapir"   %% "tapir-prometheus-metrics"               % tapirV,
      "io.prometheus"                  % "prometheus-metrics-instrumentation-jvm" % prometheusV,
      "com.softwaremill.sttp.apispec" %% "openapi-circe-yaml"                     % apispecV,
      "io.github.iltotore"            %% "iron"                                   % ironV,
      "io.github.iltotore"            %% "iron-pureconfig"                        % ironV,
      "com.github.pureconfig"         %% "pureconfig-core"                        % pureconfigV,
      "com.github.pureconfig"         %% "pureconfig-squants"                     % pureconfigV,
      "com.augustnagro"               %% "magnum"                                 % magnumV,
      "org.xerial"                     % "sqlite-jdbc"                            % sqliteV,
      "org.flywaydb"                   % "flyway-core"                            % flywayV,
      "org.flywaydb"                   % "flyway-database-nc-sqlite"              % flywayV,
      "org.typelevel"                 %% "cats-core"                              % catsV,
      "io.circe"                      %% "circe-core"                             % circeV,
      "io.circe"                      %% "circe-parser"                           % circeV,
      "org.scodec"                    %% "scodec-bits"                            % scodecV,
      "org.typelevel"                 %% "squants"                                % squantsV,
      "net.coobird"                    % "thumbnailator"                          % thumbnailatorV,
      "dev.optics"                    %% "monocle-macro"                          % monocleV,
      "com.softwaremill.ox"           %% "core"                                   % oxV,
      "org.slf4j"                      % "slf4j-simple"                           % slf4jV    % Runtime,
      "com.tngtech.archunit"           % "archunit"                               % archUnitV % Test,
      "org.scalameta"                 %% "munit"                                  % munitV    % Test,
      "com.softwaremill.sttp.tapir"   %% "tapir-sttp-stub-server"                 % tapirV    % Test
    )
  )
