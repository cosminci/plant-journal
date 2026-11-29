package gardening.adapters.sqlite

final case class DatabaseCorruption(err: Throwable) extends RuntimeException(err)

@SuppressWarnings(Array("org.wartremover.warts.TryPartial"))
private[sqlite] def trust[A](decodeResult: Either[Throwable, A]): A =
  decodeResult.left.map(DatabaseCorruption.apply).toTry.get
