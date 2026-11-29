package gardening.capabilities

import java.util.concurrent.locks.ReentrantLock

trait ExclusiveLock:
  def exclusively[A](operation: => A): A

object ExclusiveLock:

  def make(): ExclusiveLock = LiveExclusiveLock()

  final private class LiveExclusiveLock extends ExclusiveLock:
    private val mutex = ReentrantLock()

    override def exclusively[A](operation: => A): A =
      mutex.lock()
      try operation
      finally mutex.unlock()
