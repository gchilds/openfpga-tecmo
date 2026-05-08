/*
 * See notes: "JTOPL sample cadence/jitter" diagnostic.
 */
package arcadia.snd

import chisel3._
import chiseltest._
import chiseltest.simulator.VerilatorBackendAnnotation
import org.scalatest._
import flatspec.AnyFlatSpec
import matchers.should.Matchers

class JTOPLSampleCadenceTest extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "produce a stable sample strobe cadence" in {
    val clockFreq = 48_000_000.0
    val sampleFreq = 4_000_000.0

    test(new JTOPL(clockFreq, sampleFreq)).withAnnotations(Seq(VerilatorBackendAnnotation)) { dut =>
      // Verilator-backed blackboxes can legitimately run long without "idle" interactions,
      // so disable the default 1000-cycle timeout.
      dut.clock.setTimeout(0)

      dut.io.cpu.wr.poke(false.B)
      dut.io.cpu.addr.poke(0.U)
      dut.io.cpu.din.poke(0.U)

      // Collect periods between successive valid pulses.
      val periods = scala.collection.mutable.ArrayBuffer.empty[Int]
      var lastPulseCycle: Option[Long] = None
      var prevValid = false

      val maxCycles = 2_000_000 // ample headroom; should find many pulses quickly
      var cycle: Long = 0
      while (cycle < maxCycles && periods.length < 2000) {
        val valid = dut.io.audio.valid.peekBoolean()
        val rising = valid && !prevValid
        prevValid = valid

        if (rising) {
          lastPulseCycle match {
            case Some(prev) =>
              periods += (cycle - prev).toInt
            case None => // first pulse
          }
          lastPulseCycle = Some(cycle)
        }
        dut.clock.step()
        cycle += 1
      }

      periods.length should be > 100

      // Ignore initial warm-up transients.
      val stable = periods.drop(10)
      stable.length should be > 50

      val minP = stable.min
      val maxP = stable.max
      val avgP = stable.sum.toDouble / stable.length.toDouble
      val impliedHz = clockFreq / avgP

      // The cadence should be stable (or very close).
      (maxP - minP) should be <= 1

      // Note: `sampleFreq` is the `cen` rate into the blackbox; the blackbox's `sample`
      // strobe is an internal audio-rate event and does not necessarily match `cen`.
      minP should be > 0

      // Print to stdout so it shows up reliably in mill output.
      println(f"JTOPL sample cadence: periods(min=$minP, max=$maxP, avg=$avgP%.3f cycles) -> implied ${impliedHz}%.2f Hz @ ${clockFreq}%.0f Hz clock")
    }
  }
}

