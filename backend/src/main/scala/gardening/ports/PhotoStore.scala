package gardening.ports

import gardening.domain.*
import gardening.domain.plants.*

import PhotoStore.DeletePhotoResult
import PhotoStore.ListPhotosResult
import PhotoStore.InsertPhotoResult

trait PhotoStore:
  def add(photo: PlantPhoto): InsertPhotoResult
  def remove(photo: PhotoId): DeletePhotoResult
  def list(plant: PlantId, window: PhotoWindow): ListPhotosResult

object PhotoStore:

  enum ListPhotosResult:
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
