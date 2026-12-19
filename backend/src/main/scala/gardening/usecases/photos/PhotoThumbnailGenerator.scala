package gardening.usecases.photos

import gardening.domain.plants.PhotoContent

import PhotoThumbnailGenerator.ThumbnailDerivationResult

trait PhotoThumbnailGenerator:
  def derive(original: PhotoContent): ThumbnailDerivationResult

object PhotoThumbnailGenerator:
  enum ThumbnailDerivationResult:
    case Derived(thumbnail: PhotoContent)
    case DerivationFailed(reason: Throwable)
