package gardening.usecases

import cats.syntax.option.*
import gardening.capabilities.TestImplicits
import gardening.domain.*
import gardening.domain.operations.ActionType.{NoAction, Pesticide, Watered}
import gardening.domain.operations.MoistureLevel.Wet
import gardening.domain.operations.OperationDetails.{Care, Repot}
import gardening.ports.OperationStore.InvalidOperationReferences
import gardening.ports.PesticideStore.{AddPesticideResult, ListPesticidesResult}
import gardening.ports.SubstrateStore.*
import gardening.usecases.OperationReferenceValidator.ValidateReferencesResult
import gardening.usecases.PesticideCatalog.{ChangePesticideResult, FindUnavailablePesticidesResult}
import gardening.usecases.SubstrateCatalog.{AddSubstrateMixResult, ChangeSubstrateComponentResult, FindUnavailableComponentsResult}
import io.github.iltotore.iron.autoRefine

import java.util.UUID

import language.experimental.captureChecking

class OperationReferenceValidatorComponentTest extends munit.FunSuite with TestImplicits:

  private val retainedPesticide = PesticideId(buildUuid(13))
  private val addedPesticide    = PesticideId(buildUuid(17))
  private val perliteId         = SubstrateComponentId(buildUuid(3))
  private val addedComponent    = SubstrateComponentId(buildUuid(7))
  private val substrate         = Substrate.of(List(SubstratePart(perliteId, share = 100))).getOrElse(fail("invalid substrate"))
  private val mixed             =
    Substrate.of(List(SubstratePart(perliteId, share = 50), SubstratePart(addedComponent, share = 50))).getOrElse(fail("invalid substrate"))
  private val care      = Care(actions = Set(Watered), pesticides = Set.empty, moisture = Wet, maybeNote = none)
  private val treatment = care.copy(actions = Set(Pesticide), pesticides = Set(retainedPesticide))
  private val repot     = Repot(substrate, maybeNote = none)

  test("should accept available additions without rejecting retained references"):
    val validator = buildValidator(
      pesticideAvailability = Map(Set(addedPesticide) -> FindUnavailablePesticidesResult.Found(Set.empty)),
      componentAvailability = Map(Set(addedComponent) -> FindUnavailableComponentsResult.Checked(Set.empty))
    )

    val pesticides = validator.validate(treatment.copy(pesticides = Set(retainedPesticide, addedPesticide)), maybePrevious = treatment.some)
    val components = validator.validate(Repot(mixed, maybeNote = none), maybePrevious = repot.some)

    assertEquals(pesticides, ValidateReferencesResult.Valid)
    assertEquals(components, ValidateReferencesResult.Valid)

  test("should reject unavailable references added to a new or edited operation"):
    val selectedPesticides = Set(retainedPesticide, addedPesticide)
    val selectedComponents = Set(perliteId, addedComponent)
    val pesticides         = List(selectedPesticides, Set(addedPesticide)).map(ids => ids -> FindUnavailablePesticidesResult.Found(ids)).toMap
    val components         = List(selectedComponents, Set(addedComponent)).map(ids => ids -> FindUnavailableComponentsResult.Checked(ids)).toMap
    val validator          = buildValidator(pesticideAvailability = pesticides, componentAvailability = components)
    val revisedTreatment   = treatment.copy(pesticides = selectedPesticides)
    val revisedRepot       = Repot(mixed, maybeNote = none)
    val unknownPesticides  = ValidateReferencesResult.Invalid(InvalidOperationReferences.UnknownPesticides(selectedPesticides))
    val unknownComponents  = ValidateReferencesResult.Invalid(InvalidOperationReferences.UnknownSubstrateComponents(selectedComponents))
    val unknownPesticide   = ValidateReferencesResult.Invalid(InvalidOperationReferences.UnknownPesticides(Set(addedPesticide)))
    val unknownComponent   = ValidateReferencesResult.Invalid(InvalidOperationReferences.UnknownSubstrateComponents(Set(addedComponent)))

    assertEquals(validator.validate(revisedTreatment, maybePrevious = None), unknownPesticides)
    assertEquals(validator.validate(revisedTreatment, maybePrevious = treatment.some), unknownPesticide)
    assertEquals(validator.validate(revisedRepot, maybePrevious = None), unknownComponents)
    assertEquals(validator.validate(revisedRepot, maybePrevious = repot.some), unknownComponent)

  test("should accept retained references without reading the catalogs"):
    val validator = buildValidator()

    assertEquals(validator.validate(treatment, maybePrevious = treatment.some), ValidateReferencesResult.Valid)
    assertEquals(validator.validate(repot, maybePrevious = repot.some), ValidateReferencesResult.Valid)

  test("should treat references from a different previous operation type as added"):
    val validator = buildValidator(
      pesticideAvailability = Map(Set(retainedPesticide) -> FindUnavailablePesticidesResult.Found(Set.empty)),
      componentAvailability = Map(Set(perliteId) -> FindUnavailableComponentsResult.Checked(Set.empty))
    )

    assertEquals(validator.validate(treatment, maybePrevious = repot.some), ValidateReferencesResult.Valid)
    assertEquals(validator.validate(repot, maybePrevious = treatment.some), ValidateReferencesResult.Valid)

  test("should reject inconsistent care actions without reading the catalogs"):
    val validator   = buildValidator()
    val invalidCare = List(
      Care(actions = Set(Watered), pesticides = Set(retainedPesticide), moisture = Wet, maybeNote = none),
      Care(actions = Set(NoAction, Watered), pesticides = Set.empty, moisture = Wet, maybeNote = none)
    )

    invalidCare.foreach: details =>
      val expected = ValidateReferencesResult.Invalid(InvalidOperationReferences.InvalidCareActions)
      assertEquals(validator.validate(details, maybePrevious = None), expected)
      assertEquals(validator.validate(details, maybePrevious = care.some), expected)

  test("should preserve catalog read failures"):
    val failure   = RuntimeException("catalog unavailable")
    val validator = buildValidator(
      pesticideAvailability = Map(Set(retainedPesticide) -> FindUnavailablePesticidesResult.Failure(failure)),
      componentAvailability = Map(Set(perliteId) -> FindUnavailableComponentsResult.ReadFailed(failure))
    )

    assertEquals(validator.validate(treatment, maybePrevious = None), ValidateReferencesResult.ReadFailed(failure))
    assertEquals(validator.validate(repot, maybePrevious = None), ValidateReferencesResult.ReadFailed(failure))

  private def buildValidator(
      pesticideAvailability: Map[Set[PesticideId], FindUnavailablePesticidesResult] = Map.empty,
      componentAvailability: Map[Set[SubstrateComponentId], FindUnavailableComponentsResult] = Map.empty
  ) =
    val substrateCatalog = new SubstrateCatalog:
      override def findUnavailableComponents(selected: Set[SubstrateComponentId]): FindUnavailableComponentsResult =
        componentAvailability.getOrElse(selected, fail(s"unexpected component check for $selected"))
      override def getSubstrateComponents: GetSubstrateComponentsResult = fail("validation must not list substrate components")
      override def addSubstrateComponent(data: SubstrateComponentData): AddSubstrateComponentResult =
        fail("validation must not write substrate components")
      override def editSubstrateComponent(id: SubstrateComponentId, data: SubstrateComponentData): ChangeSubstrateComponentResult =
        fail("validation must not edit substrate components")
      override def archiveSubstrateComponent(id: SubstrateComponentId): ChangeSubstrateComponentResult =
        fail("validation must not archive substrate components")
      override def getSubstrateMixes: GetSubstrateMixesResult = fail("validation must not read substrate mixes")
      override def addSubstrateMix(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate): AddSubstrateMixResult =
        fail("validation must not write substrate mixes")
      override def deleteSubstrateMix(id: UUID): DeleteSubstrateMixResult = fail("validation must not delete substrate mixes")
    val pesticideCatalog = new PesticideCatalog:
      override def findUnavailable(selected: Set[PesticideId]): FindUnavailablePesticidesResult =
        pesticideAvailability.getOrElse(selected, fail(s"unexpected pesticide check for $selected"))
      override def list: ListPesticidesResult                                        = fail("validation must not list pesticides")
      override def add(data: PesticideData): AddPesticideResult                      = fail("validation must not write pesticides")
      override def edit(id: PesticideId, data: PesticideData): ChangePesticideResult = fail("validation must not edit pesticides")
      override def archive(id: PesticideId): ChangePesticideResult                   = fail("validation must not archive pesticides")
    OperationReferenceValidator.make(using substrateCatalog, pesticideCatalog)
