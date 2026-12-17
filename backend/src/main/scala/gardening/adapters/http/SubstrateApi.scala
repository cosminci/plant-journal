package gardening.adapters.http

import cats.syntax.either.*
import gardening.domain.*
import gardening.ports.SubstrateStore.*
import gardening.usecases.SubstrateCatalog
import gardening.usecases.SubstrateCatalog.{AddSubstrateMixResult, ChangeSubstrateComponentResult}
import io.circe.derivation.{ConfiguredCodec, ConfiguredEnumCodec}
import io.circe.{Codec, Decoder, Encoder}
import sttp.model.StatusCode
import sttp.shared.Identity
import sttp.tapir.*
import sttp.tapir.generic.auto.*
import sttp.tapir.json.circe.*
import sttp.tapir.server.ServerEndpoint

import java.util.UUID
import scala.util.Try

import Codecs.given

object SubstrateApi:

  private val componentMissing     = ApiError("substrate component not found")
  private val invalidComponentId   = ApiError("invalid substrate component id")
  private val componentsReadFailed = ApiError("substrate components could not be read")
  private val componentWriteFailed = ApiError("substrate component could not be saved")
  private val componentArchived    = ApiError("substrate component is archived")
  private val alreadyArchived      = ApiError("substrate component is already archived")
  private val archiveFailed        = ApiError("substrate component could not be archived")
  private val componentEditErrors  = oneOf[ApiError](
    oneOfVariantExactMatcher(StatusCode.BadRequest, jsonBody[ApiError])(invalidComponentId),
    oneOfVariantExactMatcher(StatusCode.NotFound, jsonBody[ApiError])(componentMissing),
    oneOfVariantExactMatcher(StatusCode.Conflict, jsonBody[ApiError])(componentArchived),
    oneOfDefaultVariant(statusCode(StatusCode.InternalServerError).and(jsonBody[ApiError]))
  )
  private val componentArchiveErrors = oneOf[ApiError](
    oneOfVariantExactMatcher(StatusCode.BadRequest, jsonBody[ApiError])(invalidComponentId),
    oneOfVariantExactMatcher(StatusCode.NotFound, jsonBody[ApiError])(componentMissing),
    oneOfVariantExactMatcher(StatusCode.Conflict, jsonBody[ApiError])(alreadyArchived),
    oneOfDefaultVariant(statusCode(StatusCode.InternalServerError).and(jsonBody[ApiError]))
  )

  private val mixesReadFailed    = ApiError("substrate mixes could not be read")
  private val mixWriteFailed     = ApiError("substrate mix could not be saved")
  private val duplicateSubstrate = ApiError("a substrate mix with these components already exists")
  private val invalidMixId       = ApiError("invalid substrate mix id")
  private val mixDeleteFailed    = ApiError("substrate mix could not be deleted")
  private val addMixErrors       = oneOf[ApiError](
    oneOfVariantExactMatcher(StatusCode.Conflict, jsonBody[ApiError])(duplicateSubstrate),
    oneOfDefaultVariant(statusCode(StatusCode.InternalServerError).and(jsonBody[ApiError]))
  )
  private val deleteMixErrors = oneOf[ApiError](
    oneOfVariantExactMatcher(StatusCode.BadRequest, jsonBody[ApiError])(invalidMixId),
    oneOfDefaultVariant(statusCode(StatusCode.InternalServerError).and(jsonBody[ApiError]))
  )

  private val catalogEndpoint = endpoint.errorOut(ApiError.generic)
  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private val listSubstrateComponentsEndpoint = catalogEndpoint.get.in("substrates" / "components")
    .out(jsonBody[Vector[SubstrateComponent]]).summary("List substrate components")
  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private val addSubstrateComponentEndpoint = catalogEndpoint.post.in("substrates" / "components").in(jsonBody[SubstrateComponentData])
    .out(statusCode(StatusCode.Created)).out(jsonBody[SubstrateComponent]).summary("Add a substrate component")
  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private val editSubstrateComponentEndpoint =
    endpoint.put.in("substrates" / "components" / path[String]("componentId")).in(jsonBody[SubstrateComponentData])
      .errorOut(componentEditErrors).out(jsonBody[SubstrateComponent]).summary("Edit a substrate component")
  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private val archiveSubstrateComponentEndpoint = endpoint.post.in("substrates" / "components" / path[String]("componentId") / "archive")
    .errorOut(componentArchiveErrors).out(jsonBody[SubstrateComponent]).summary("Archive a substrate component")

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private val getMixesEndpoint = catalogEndpoint.get.in("substrates" / "mixes").out(jsonBody[Vector[SubstrateMix]]).summary("List substrate mixes")
  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private val addMixEndpoint = endpoint.post.in("substrates" / "mixes").in(jsonBody[SubstrateMixData])
    .errorOut(addMixErrors).out(statusCode(StatusCode.Created)).out(jsonBody[SubstrateMix]).summary("Save a substrate mix")
  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private val deleteMixEndpoint = endpoint.delete.in("substrates" / "mixes" / path[String]("mixId"))
    .errorOut(deleteMixErrors).out(statusCode(StatusCode.NoContent)).summary("Delete a substrate mix")

  private[http] val publicEndpoints: List[AnyEndpoint] =
    List(
      listSubstrateComponentsEndpoint,
      addSubstrateComponentEndpoint,
      editSubstrateComponentEndpoint,
      archiveSubstrateComponentEndpoint,
      getMixesEndpoint,
      addMixEndpoint,
      deleteMixEndpoint
    )

  def serverEndpoints(using catalog: SubstrateCatalog): List[ServerEndpoint[Any, Identity]] =
    componentEndpoints ++ mixEndpoints

  private def componentEndpoints(using catalog: SubstrateCatalog) =
    val listComponents = listSubstrateComponentsEndpoint.handle: _ =>
      catalog.getSubstrateComponents match
        case GetSubstrateComponentsResult.Read(components) => components.asRight[(StatusCode, ApiError)]
        case _: GetSubstrateComponentsResult.ReadFailed    =>
          (StatusCode.InternalServerError, componentsReadFailed).asLeft[Vector[SubstrateComponent]]
    val addComponent = addSubstrateComponentEndpoint.handle: data =>
      catalog.addSubstrateComponent(data) match
        case AddSubstrateComponentResult.Added(component) => component.asRight[(StatusCode, ApiError)]
        case _: AddSubstrateComponentResult.AddFailed     =>
          (StatusCode.InternalServerError, componentWriteFailed).asLeft[SubstrateComponent]
    val editComponent = editSubstrateComponentEndpoint.handle: (encodedId, data) =>
      SubstrateComponentId.parse(encodedId).fold(invalidComponentId.asLeft[SubstrateComponent]): id =>
        catalog.editSubstrateComponent(id, data) match
          case ChangeSubstrateComponentResult.Updated(component) => component.asRight[ApiError]
          case ChangeSubstrateComponentResult.ComponentMissing   => componentMissing.asLeft[SubstrateComponent]
          case ChangeSubstrateComponentResult.ComponentArchived  => componentArchived.asLeft[SubstrateComponent]
          case _: ChangeSubstrateComponentResult.UpdateFailed    => componentWriteFailed.asLeft[SubstrateComponent]
    val archiveComponent = archiveSubstrateComponentEndpoint.handle: encodedId =>
      SubstrateComponentId.parse(encodedId).fold(invalidComponentId.asLeft[SubstrateComponent]): id =>
        catalog.archiveSubstrateComponent(id) match
          case ChangeSubstrateComponentResult.Updated(component) => component.asRight[ApiError]
          case ChangeSubstrateComponentResult.ComponentMissing   => componentMissing.asLeft[SubstrateComponent]
          case ChangeSubstrateComponentResult.ComponentArchived  => alreadyArchived.asLeft[SubstrateComponent]
          case _: ChangeSubstrateComponentResult.UpdateFailed    => archiveFailed.asLeft[SubstrateComponent]
    List(listComponents, addComponent, editComponent, archiveComponent)

  private def mixEndpoints(using catalog: SubstrateCatalog) =
    val listMixes = getMixesEndpoint.handle: _ =>
      catalog.getSubstrateMixes match
        case GetSubstrateMixesResult.Read(mixes)   => mixes.asRight[(StatusCode, ApiError)]
        case _: GetSubstrateMixesResult.ReadFailed =>
          (StatusCode.InternalServerError, mixesReadFailed).asLeft[Vector[SubstrateMix]]
    val addMix = addMixEndpoint.handle: data =>
      catalog.addSubstrateMix(data.name, data.maybeNotes, data.substrate) match
        case AddSubstrateMixResult.Added(mix)         => mix.asRight[ApiError]
        case AddSubstrateMixResult.DuplicateSubstrate => duplicateSubstrate.asLeft[SubstrateMix]
        case _: AddSubstrateMixResult.AddFailed       => mixWriteFailed.asLeft[SubstrateMix]
    val deleteMix = deleteMixEndpoint.handle: encodedId =>
      Try(UUID.fromString(encodedId)).toOption.fold(invalidMixId.asLeft[Unit]): id =>
        catalog.deleteSubstrateMix(id) match
          case DeleteSubstrateMixResult.Deleted         => ().asRight[ApiError]
          case _: DeleteSubstrateMixResult.DeleteFailed => mixDeleteFailed.asLeft[Unit]
    List(listMixes, addMix, deleteMix)

  private case class SubstrateMixData(name: SubstrateMixName, maybeNotes: Option[SubstrateMixNotes], substrate: Substrate)

  private given Codec[SubstrateComponentName] =
    Codec.from(Decoder.decodeString.map(SubstrateComponentName.apply), Encoder.encodeString.contramap(_.value))
  private given Codec[SubstrateComponentInfo] =
    Codec.from(Decoder.decodeString.map(SubstrateComponentInfo.apply), Encoder.encodeString.contramap(_.value))
  private given Codec[SubstrateComponentStatus]        = ConfiguredEnumCodec.derived
  private given Codec.AsObject[SubstrateComponentData] = ConfiguredCodec.derived
  private given Codec.AsObject[SubstrateComponent]     = ConfiguredCodec.derived

  private given Codec[SubstrateMixName]  = Codec.from(Decoder.decodeString.map(SubstrateMixName.apply), Encoder.encodeString.contramap(_.value))
  private given Codec[SubstrateMixNotes] = Codec.from(Decoder.decodeString.map(SubstrateMixNotes.apply), Encoder.encodeString.contramap(_.value))
  private given Codec.AsObject[SubstrateMixData] = ConfiguredCodec.derived
  private given Codec.AsObject[SubstrateMix]     = ConfiguredCodec.derived

  private given Schema[SubstrateComponentName] = Schema.string
  private given Schema[SubstrateComponentInfo] = Schema.string
  // JSON bodies use Circe; Tapir does not invoke these enum schema mappings at runtime.
  // $COVERAGE-OFF$
  private given Schema[SubstrateComponentStatus] = Codecs.enumSchema[SubstrateComponentStatus]
  // $COVERAGE-ON$
  private given Schema[SubstrateComponentData] = Schema.derived[SubstrateComponentData]
    .modify(_.maybeInfo)(_.copy(isOptional = false).nullable)

  private given Schema[SubstrateMixName]  = Schema.string
  private given Schema[SubstrateMixNotes] = Schema.string
  private given Schema[SubstrateMixData]  = Schema.derived[SubstrateMixData]
    .modify(_.maybeNotes)(_.copy(isOptional = false).nullable)
    .modify(_.substrate)(_.copy(isOptional = false))
  private given Schema[SubstrateMix] = Schema.derived[SubstrateMix]
    .modify(_.maybeNotes)(_.copy(isOptional = false).nullable)
    .modify(_.substrate)(_.copy(isOptional = false))
