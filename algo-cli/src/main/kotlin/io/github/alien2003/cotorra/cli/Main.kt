package io.github.alien2003.cotorra.cli

import io.github.alien2003.cotorra.cli.replay.ReplayCommand
import io.github.alien2003.cotorra.cli.synthetic.SimulateCommand
import io.github.alien2003.cotorra.cli.walch.WalchSim
import java.nio.file.Path
import kotlin.system.exitProcess

private const val USAGE_ERROR = 2

private const val WALCH_SIM_ARG_COUNT = 3

private val USAGE =
    """
    usage: algo-cli <command>
      simulate                        synthetic sanity checks 1-10 (protocol section 10)
      replay <night log>              re-derive the decisions of a night log and compare
      walch-sim <converted dir> <out> simulate the Walch alarms and write the report (protocol sections 5-8)
    """.trimIndent()

/** Entry point of the offline detector runner (ADR 0006, `docs/prereg/walch-protocol.md`). */
fun main(args: Array<String>) {
    val code =
        when {
            args.size == 1 && args[0] == "simulate" -> {
                SimulateCommand.run(System.out)
            }

            args.size == 2 && args[0] == "replay" -> {
                ReplayCommand.run(Path.of(args[1]), System.out)
            }

            args.size == WALCH_SIM_ARG_COUNT && args[0] == "walch-sim" -> {
                WalchSim.run(Path.of(args[1]), Path.of(args[2]), System.out)
            }

            args.isEmpty() || args[0] in setOf("-h", "--help") -> {
                println(USAGE)
                0
            }

            else -> {
                System.err.println(USAGE)
                USAGE_ERROR
            }
        }
    System.out.flush()
    if (code != 0) exitProcess(code)
}
