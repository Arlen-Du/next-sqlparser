package com.arlenet.sqlparser.data;

public class LinageShip<T> {
    public T from;

    public T to;

    public LinageShip(T from, T to) {
        this.from = from;
        this.to = to;
    }
}
