# Builds the shared source library and the sky_pipe example.
CC ?= gcc
CFLAGS ?= -O2 -g -Wall -Wextra -fPIC -pthread
OUT ?= out

all: $(OUT)/libskysource.so $(OUT)/libskysource.a $(OUT)/sky_pipe

$(OUT)/skysource.o: skysource/skysource.c skysource/skysource.h
	@mkdir -p $(OUT)
	$(CC) $(CFLAGS) -c $< -o $@

$(OUT)/libskysource.a: $(OUT)/skysource.o
	ar rcs $@ $<

$(OUT)/libskysource.so: $(OUT)/skysource.o
	$(CC) -shared -pthread $< -o $@

$(OUT)/sky_pipe: tools/sky_pipe.c $(OUT)/libskysource.a
	$(CC) $(CFLAGS) $< $(OUT)/libskysource.a -o $@


clean:
	rm -rf $(OUT)
