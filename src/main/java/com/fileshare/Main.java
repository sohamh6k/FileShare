package com.fileshare;

import com.fileshare.cli.CommandLineInterface;

public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(new CommandLineInterface().run(args));
    }
}