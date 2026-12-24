/*
 * lekick: unstick Bluetooth LE connections on the Commodore Callback 8020.
 *
 * After an LE link comes up, Linux asks the controller for the peer's feature
 * list and holds back all traffic until the answer arrives. With the OnePlus
 * Watch 4, the Callback's controller accepts that request but never answers.
 * Asking again does not help: the answer is missing from the controller's LE
 * event mask. Linux enables it only if the controller lists the request as
 * supported, yet sends the request regardless. This program enables every LE
 * event up to Bluetooth 5.0, and does so again whenever a link gets stuck.
 * Confirmed on Sailfish OS 5.3.0.27, kernel 6.6.89.
 *
 * Run as root:  ./lekick hci1
 * Build:        zig cc -target aarch64-linux-musl -static -Os -o lekick lekick.c
 */
#include <errno.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#define BTPROTO_HCI 1
#define SOL_HCI 0
#define HCI_FILTER 2
#define PKT_COMMAND 0x01
#define PKT_EVENT 0x04
#define EVT_DISCONNECTED 0x05
#define EVT_COMMAND_COMPLETE 0x0e
#define EVT_COMMAND_STATUS 0x0f
#define EVT_LE_META 0x3e
#define LE_CONNECTED 0x01
#define LE_FEATURES 0x04
#define LE_CONNECTED_ENHANCED 0x0a
#define OP_SET_EVENT_MASK 0x2001
#define OP_READ_FEATURES 0x2016

#define FIRST_WAIT_MS 900 /* length and PHY updates finish at about 620 ms */
#define NEXT_WAIT_MS 1500
#define MAX_TRIES 5

struct sockaddr_hci {
    uint16_t family, dev, channel;
};

struct hci_filter {
    uint32_t type_mask, event_mask[2];
    uint16_t opcode;
};

static int64_t now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static void say(const char *text, int a, int b) {
    char clock[16];
    time_t t = time(NULL);
    strftime(clock, sizeof clock, "%H:%M:%S", localtime(&t));
    printf("%s ", clock);
    printf(text, a, b);
    putchar('\n');
    fflush(stdout);
}

/* A power cycle resets the mask, hence the repeat on stuck links. */
static void enable_events(int fd) {
    /* Bits 0 to 19: connection complete up to channel selection algorithm. */
    const uint8_t c[] = {PKT_COMMAND, OP_SET_EVENT_MASK & 0xff, OP_SET_EVENT_MASK >> 8, 8,
                         0xff, 0xff, 0x0f, 0, 0, 0, 0, 0};
    if (write(fd, c, sizeof c) < 0) perror("write mask");
}

int main(int argc, char **argv) {
    const char *name = argc > 1 ? argv[1] : "hci1";
    int dev = atoi(strncmp(name, "hci", 3) ? name : name + 3);

    int fd = socket(AF_BLUETOOTH, SOCK_RAW | SOCK_CLOEXEC, BTPROTO_HCI);
    if (fd < 0) {
        perror("socket (are you root?)");
        return 1;
    }
    struct hci_filter filter = {
        .type_mask = 1u << PKT_EVENT,
        .event_mask = {1u << EVT_DISCONNECTED | 1u << EVT_COMMAND_COMPLETE | 1u << EVT_COMMAND_STATUS, 1u << (EVT_LE_META - 32)},
    };
    if (setsockopt(fd, SOL_HCI, HCI_FILTER, &filter, sizeof filter) < 0) {
        perror("filter");
        return 1;
    }
    struct sockaddr_hci address = {AF_BLUETOOTH, (uint16_t)dev, 0};
    if (bind(fd, (struct sockaddr *)&address, sizeof address) < 0) {
        perror("bind");
        return 1;
    }
    say("Watching hci%d", dev, 0);
    enable_events(fd);

    int handle = -1; /* the link still waiting for its feature list */
    int tries = 0;
    int64_t due = 0;
    for (;;) {
        int wait = -1;
        if (handle >= 0) {
            int64_t left = due - now_ms();
            wait = left > 0 ? (int)left : 0;
        }
        struct pollfd p = {.fd = fd, .events = POLLIN};
        int ready = poll(&p, 1, wait);
        if (ready < 0 && errno != EINTR) {
            perror("poll");
            return 1;
        }

        if (ready > 0) {
            uint8_t b[260];
            ssize_t n = read(fd, b, sizeof b);
            if (n <= 0) {
                perror("read");
                return 1;
            }
            const uint8_t *d = b + 3; /* packet type, event code, length */
            if (n >= 7 && b[1] == EVT_LE_META) {
                int h = (d[2] | d[3] << 8) & 0x0fff;
                if ((d[0] == LE_CONNECTED || d[0] == LE_CONNECTED_ENHANCED) && n >= 8 && d[1] == 0) {
                    say("Link %d up, role %d (0 = the phone called)", h, d[4]);
                    if (d[4] == 0) {
                        handle = h;
                        tries = 0;
                        due = now_ms() + FIRST_WAIT_MS;
                    }
                } else if (d[0] == LE_FEATURES) {
                    say("Link %d feature list arrived, status 0x%02x", h, d[1]);
                    if (h == handle) handle = -1;
                }
            } else if (n >= 7 && b[1] == EVT_DISCONNECTED) {
                int h = (d[1] | d[2] << 8) & 0x0fff;
                say("Link %d down, reason 0x%02x", h, d[3]);
                if (h == handle) handle = -1;
            } else if (n >= 7 && b[1] == EVT_COMMAND_COMPLETE && (d[1] | d[2] << 8) == OP_SET_EVENT_MASK) {
                say("Event mask set, status 0x%02x", d[3], 0);
            } else if (n >= 7 && b[1] == EVT_COMMAND_STATUS && (d[2] | d[3] << 8) == OP_READ_FEATURES) {
                say("Request answered with status 0x%02x", d[0], 0);
            }
        }

        if (handle >= 0 && now_ms() >= due) {
            if (tries == MAX_TRIES) {
                say("Link %d: no answer after %d requests, giving up", handle, tries);
                handle = -1;
                continue;
            }
            uint8_t c[] = {PKT_COMMAND, OP_READ_FEATURES & 0xff, OP_READ_FEATURES >> 8, 2,
                           (uint8_t)handle, (uint8_t)(handle >> 8)};
            tries++;
            say("Link %d is stuck, asking again (%d)", handle, tries);
            enable_events(fd);
            if (write(fd, c, sizeof c) < 0) perror("write");
            due = now_ms() + NEXT_WAIT_MS;
        }
    }
}
