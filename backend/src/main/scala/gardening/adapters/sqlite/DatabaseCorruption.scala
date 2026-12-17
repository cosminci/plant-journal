package gardening.adapters.sqlite

final case class DatabaseCorruption(err: Throwable) extends RuntimeException(err)

@SuppressWarnings(Array("org.wartremover.warts.Throw"))
private[sqlite] def decodeOrThrowCorruption[A](decodeResult: Either[Throwable, A]): A =
  decodeResult.fold(err => throw DatabaseCorruption(err), identity) // scalafix:ok DisableSyntax.throw
