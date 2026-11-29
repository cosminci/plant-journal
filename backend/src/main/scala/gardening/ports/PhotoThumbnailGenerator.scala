package gardening.ports

import PhotoThumbnailGenerator.ThumbnailDerivationResult
import gardening.domain.plants.PhotoContent

trait PhotoThumbnailGenerator:
  def derive(original: PhotoContent): ThumbnailDerivationResult

object PhotoThumbnailGenerator:
  enum ThumbnailDerivationResult:
    case Derived(thumbnail: PhotoContent)
    case DerivationFailed(reason: Throwable)
