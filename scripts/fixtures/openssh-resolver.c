#include <stddef.h>

#define HAVE_HEADER_AD 1
#define RRSET_VALIDATED 1
#define HFIXEDSZ 12
#define ERRSET_FAIL (-1)

#ifdef __ANDROID__
#define __res_state state
#else
#define RES_INIT 1
struct __res_state { int options; };
static int res_init(void) { return 0; }
#endif

#define _THREAD_PRIVATE(a,b,c) (c)
#ifndef HAVE__RES_EXTERN
struct __res_state _res;
#endif

struct response {
	struct { int qdcount, ad; } header;
	void *answer;
};
static int queries, parses;
static int response_flags, response_size = 32;
static struct response complete = { .header = {1, 1}, .answer = &complete };

static int res_query(unsigned char *answer)
{
	queries++;
	answer[2] = response_flags;
	return response_size;
}

static struct response *parse_dns_response(const unsigned char *answer, int length)
{
	(void)answer;
	(void)length;
	parses++;
	return &complete;
}

static int lookup(void)
{
	struct __res_state *_resp = _THREAD_PRIVATE(_res, _res, &_res);
	unsigned char answer[64];
	struct response *response;
	int result;

	/* initialize resolver */
	if ((_resp->options & RES_INIT) == 0 && res_init() == -1)
		return ERRSET_FAIL;

#ifdef RES_USE_DNSSEC
	_resp->options |= RES_USE_DNSSEC;
#endif /* RES_USE_DNSEC */

	int length = res_query(answer);
	/* parse result */
	response = parse_dns_response(answer, length);
	if (response->header.qdcount != 1) {
		result = ERRSET_FAIL;
		goto fail;
	}
	int flags = 0;
#ifdef HAVE_HEADER_AD
	if (response->header.ad)
		flags |= RRSET_VALIDATED;
#endif
	return flags;

fail:
	return result;
}

int main(void)
{
	int flags = lookup();
	if (queries != 1 || parses != 1)
		return 1;
#ifdef __ANDROID__
	if (flags != 0)
		return 2;

	response_size = 65;
	if (lookup() != ERRSET_FAIL || queries != 2 || parses != 1)
		return 3;
	response_size = 32;
	response_flags = 0x02;
	if (lookup() != ERRSET_FAIL || queries != 3 || parses != 1)
		return 4;
	response_size = 2;
	response_flags = 0;
	if (lookup() != ERRSET_FAIL || queries != 4 || parses != 1)
		return 5;
	response_size = 32;
	complete.answer = NULL;
	if (lookup() != ERRSET_FAIL || queries != 5 || parses != 2)
		return 6;
	return 0;
#else
	return flags != RRSET_VALIDATED;
#endif
}
