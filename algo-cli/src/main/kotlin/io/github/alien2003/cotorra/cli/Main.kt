package io.github.alien2003.cotorra.cli

/** Entry point of the offline detector runner. Commands arrive with the detector (stage 2). */
fun main(args: Array<String>) {
    if (args.isEmpty() || args[0] in setOf("-h", "--help")) {
        println("usage: algo-cli <command> [options]\n(no commands yet)")
        return
    }
    System.err.println("unknown command: ${args[0]}")
    kotlin.system.exitProcess(2)
}
