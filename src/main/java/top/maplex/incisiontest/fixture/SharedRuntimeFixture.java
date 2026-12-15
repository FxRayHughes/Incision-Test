package top.maplex.incisiontest.fixture;

public class SharedRuntimeFixture {
    public int calls;
    public String nullable() { calls++; return null; }
    public int scale(int number) { calls++; return number * 3; }
    public int host(int number) { return scale(number) + 1; }
}
