package gardening

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import munit.FunSuite

class ArchitectureTest extends FunSuite:

  private val excludeSbtTestJar: ImportOption = location => !location.contains("-tests.jar")

  private val classes = ClassFileImporter().withImportOption(excludeSbtTestJar).importPackages("gardening")

  test("should respect backend dependency boundaries"):
    val forbidden = Vector(
      "domain"       -> Vector("capabilities", "ports", "usecases", "adapters", "app"),
      "capabilities" -> Vector("domain", "ports", "usecases", "adapters", "app"),
      "ports"        -> Vector("capabilities", "usecases", "adapters", "app"),
      "usecases"     -> Vector("adapters", "app"),
      "adapters"     -> Vector("app")
    )
    forbidden.foreach: (layer, dependencies) =>
      noClasses()
        .that()
        .resideInAPackage(s"gardening.$layer..")
        .should()
        .dependOnClassesThat()
        .resideInAnyPackage(dependencies.map(dependency => s"gardening.$dependency..")*)
        .check(classes)
    slices().matching("gardening.adapters.(*)..").should().notDependOnEachOther().check(classes)
