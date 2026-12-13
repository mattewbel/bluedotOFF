package app.bluedotoff.core

/** A current-state getter returned incomplete metadata. Only callers still in a read-only phase may retry. */
class CurrentStateUnavailableException(message:String):RuntimeException(message)
