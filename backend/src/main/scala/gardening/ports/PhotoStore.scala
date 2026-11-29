package gardening.ports

import PhotoStore.{DeletePhotoResult, GetPhotosResult, InsertPhotoResult}
import gardening.domain.*
import gardening.domain.plants.*

trait PhotoStore:
  def addPhoto(photo: PlantPhoto): InsertPhotoResult
  def removePhoto(photo: PhotoId): DeletePhotoResult
  def getPhotos(plant: PlantId, window: PhotoWindow): GetPhotosResult

object PhotoStore:

  enum GetPhotosResult:
    case Read(page: PhotoPage)
    case ReadFailed(reason: Throwable)

  enum InsertPhotoResult:
    case Added(photo: PlantPhoto)
    case PlantMissing
    case AddFailed(reason: Throwable)

  enum DeletePhotoResult:
    case Removed(photo: PlantPhoto)
    case PhotoMissing
    case RemoveFailed(reason: Throwable)
