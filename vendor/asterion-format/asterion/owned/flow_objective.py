"""Shared rectified-flow training objective arithmetic, without runtime imports."""


def flow_training_coordinates(target, noise, time):
    """Actual interpolation and velocity used by the governed training path.

    Generic scalar/tensor arithmetic preserves the caller's numeric backend.
    Importing or observing this function neither acquires nor trains a model.
    """
    return (1 - time) * noise + time * target, target - noise
