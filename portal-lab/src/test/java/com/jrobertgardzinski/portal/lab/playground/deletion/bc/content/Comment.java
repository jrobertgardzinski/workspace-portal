package com.jrobertgardzinski.portal.lab.playground.deletion.bc.content;

public record Comment(String id, Meme under) implements Saveable {}
