package com.fixprice.engine.pricing;

public record ClientQuote(double bid, double ask) {
    public double mid() { return (bid + ask) / 2; }
}
