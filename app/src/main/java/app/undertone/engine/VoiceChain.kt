package app.undertone.engine

/** Everything between the microphone and the listener: convert, follow the speaker's melody, then their dynamics. */
class VoiceChain(models: VoiceModels, timbre: Timbre, steps: Int, noise: () -> Float = gaussianSource()) {
    private val converter = StreamingConverter(models, timbre, steps, noise)
    private val transfer = MelodyTransfer()
    private val shaper = SpeechShaper()

    var timbre by converter::timbre
    var steps by converter::steps
    var melody by transfer::amount
    var pitch by transfer::semitones
    var expression by shaper::expression
    var gate by shaper::gate

    fun push(x: FloatArray): FloatArray {
        transfer.input(x); shaper.input(x)
        return shaper.output(transfer.output(converter.push(x)))
    }
}
