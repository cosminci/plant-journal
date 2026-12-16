package gardening.usecases

import gardening.domain.*
import gardening.domain.operations.*
import gardening.ports.OperationStore.InvalidOperationReferences
import gardening.usecases.PesticideCatalog.FindUnavailablePesticidesResult
import gardening.usecases.SubstrateCatalog.FindUnavailableComponentsResult

import OperationReferenceValidator.ValidateReferencesResult
import language.experimental.captureChecking

trait OperationReferenceValidator:
  def validate(details: OperationDetails, maybePrevious: Option[OperationDetails]): ValidateReferencesResult

object OperationReferenceValidator:

  enum ValidateReferencesResult:
    case Valid
    case Invalid(reason: InvalidOperationReferences)
    case ReadFailed(reason: Throwable)

  def make(using
      substrateCatalog: SubstrateCatalog^,
      pesticideCatalog: PesticideCatalog^
  ): OperationReferenceValidator^{substrateCatalog, pesticideCatalog} =
    new LiveOperationReferenceValidator

  final private class LiveOperationReferenceValidator(using substrateCatalog: SubstrateCatalog^, pesticideCatalog: PesticideCatalog^)
      extends OperationReferenceValidator:

    override def validate(details: OperationDetails, maybePrevious: Option[OperationDetails]): ValidateReferencesResult =
      details match
        case care: OperationDetails.Care if hasInconsistentActions(care) =>
          ValidateReferencesResult.Invalid(InvalidOperationReferences.InvalidCareActions)
        case care: OperationDetails.Care =>
          val retained = maybePrevious.collect { case previous: OperationDetails.Care => previous.pesticides }.getOrElse(Set.empty)
          validatePesticides(care.pesticides.diff(retained))
        case repot: OperationDetails.Repot =>
          val retained = maybePrevious.collect { case previous: OperationDetails.Repot => componentIds(previous.substrate) }.getOrElse(Set.empty)
          validateSubstrateComponents(componentIds(repot.substrate).diff(retained))

    private def hasInconsistentActions(care: OperationDetails.Care) = (care.pesticides.nonEmpty && !care.actions.contains(ActionType.Pesticide)) ||
      (care.actions.contains(ActionType.NoAction) && care.actions.size > 1)

    private def componentIds(substrate: Substrate) =
      substrate.parts.iterator.map(_.componentId).toSet

    private def validatePesticides(selected: Set[PesticideId]) =
      if selected.isEmpty then ValidateReferencesResult.Valid
      else
        pesticideCatalog.findUnavailable(selected) match
          case FindUnavailablePesticidesResult.Found(unavailable) if unavailable.isEmpty => ValidateReferencesResult.Valid
          case FindUnavailablePesticidesResult.Found(unavailable)                        =>
            ValidateReferencesResult.Invalid(InvalidOperationReferences.UnknownPesticides(unavailable))
          case FindUnavailablePesticidesResult.Failure(reason) => ValidateReferencesResult.ReadFailed(reason)

    private def validateSubstrateComponents(selected: Set[SubstrateComponentId]) =
      if selected.isEmpty then ValidateReferencesResult.Valid
      else
        substrateCatalog.findUnavailableComponents(selected) match
          case FindUnavailableComponentsResult.Checked(unavailable) if unavailable.isEmpty => ValidateReferencesResult.Valid
          case FindUnavailableComponentsResult.Checked(unavailable)                        =>
            ValidateReferencesResult.Invalid(InvalidOperationReferences.UnknownSubstrateComponents(unavailable))
          case FindUnavailableComponentsResult.ReadFailed(reason) => ValidateReferencesResult.ReadFailed(reason)
